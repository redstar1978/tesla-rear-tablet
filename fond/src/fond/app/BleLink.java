package fond.app;

import android.bluetooth.*;
import android.bluetooth.le.*;
import android.content.Context;
import android.os.*;
import android.util.Log;
import java.io.ByteArrayOutputStream;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.*;

/** BLE-Transport zum Tesla: Suche, Verbindung, 2-Byte-Längenrahmen, Schreiben in MTU-Stücken. */
public final class BleLink {
    static final String TAG = "FondBLE";
    static final UUID SVC = UUID.fromString("00000211-b2d1-43f0-9b88-960cebf8b91e");
    static final UUID TX = UUID.fromString("00000212-b2d1-43f0-9b88-960cebf8b91e");
    static final UUID RX = UUID.fromString("00000213-b2d1-43f0-9b88-960cebf8b91e");
    static final UUID CCCD = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb");

    public interface Listener { void onMessage(byte[] msg); void onState(String state, boolean connected); }

    private final Context ctx; private final String name; private final Listener l;
    private final Handler h; private final HandlerThread ht;
    private BluetoothGatt gatt; private BluetoothGattCharacteristic tx;
    private int mtu = 23; private volatile boolean connected, closing;
    private final ByteArrayOutputStream rxBuf = new ByteArrayOutputStream();
    private final LinkedBlockingDeque<byte[]> chunks = new LinkedBlockingDeque<>();
    private volatile boolean writing; private int attempts;
    private BluetoothDevice device;

    public BleLink(Context ctx, String vin, Listener l) {
        this.ctx = ctx.getApplicationContext(); this.l = l; this.name = bleName(vin);
        ht = new HandlerThread("ble"); ht.start(); h = new Handler(ht.getLooper());
    }
    public static String bleName(String vin) {
        try { byte[] d = MessageDigest.getInstance("SHA-1").digest(vin.getBytes());
            StringBuilder sb = new StringBuilder("S"); for (int i = 0; i < 8; i++) sb.append(String.format("%02x", d[i])); return sb.append("C").toString();
        } catch (Exception e) { throw new RuntimeException(e); }
    }
    public boolean connected() { return connected; }

    public void start() { h.post(() -> { closing = false; attempts = 0; if (gatt == null) scan(); }); }
    public void close() {
        closing = true;
        h.post(() -> { h.removeCallbacksAndMessages(null); stopScan(); if (gatt != null) { gatt.disconnect(); gatt.close(); gatt = null; }
            connected = false; tx = null; chunks.clear(); writing = false; synchronized (rxBuf) { rxBuf.reset(); } });
    }

    // ── Suche ──
    private BluetoothLeScanner scanner;
    private final ScanCallback scanCb = new ScanCallback() {
        @Override public void onScanResult(int t, ScanResult r) {
            String n = r.getScanRecord() != null ? r.getScanRecord().getDeviceName() : null;
            if (name.equals(n)) { h.post(() -> { stopScan(); device = r.getDevice(); state("Tesla gefunden (" + r.getRssi() + " dBm)", false); connect(); }); }
        }
        @Override public void onScanFailed(int code) { state("Suche fehlgeschlagen (" + code + ")", false); retry(); }
    };
    private void scan() {
        if (closing) return;
        BluetoothAdapter a = BluetoothAdapter.getDefaultAdapter();
        if (a == null || !a.isEnabled()) { state("Bluetooth ist aus", false); h.postDelayed(this::scan, 3000); return; }
        if (device != null) { connect(); return; }
        scanner = a.getBluetoothLeScanner();
        state("Suche Tesla …", false);
        List<ScanFilter> f = Collections.singletonList(new ScanFilter.Builder().setDeviceName(name).build());
        scanner.startScan(f, new ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(), scanCb);
        h.postDelayed(() -> { if (!connected && gatt == null && scanner != null) { stopScan(); scan(); } }, 15000);
    }
    private void stopScan() { try { if (scanner != null) scanner.stopScan(scanCb); } catch (Exception e) { } scanner = null; }

    // ── Verbindung ──
    private void connect() {
        if (closing || gatt != null) return;
        attempts++;
        state("Verbinde …", false);
        gatt = device.connectGatt(ctx, false, cb, BluetoothDevice.TRANSPORT_LE);
        final BluetoothGatt g = gatt;
        h.postDelayed(() -> { if (gatt == g && !connected) { g.close(); gatt = null; retry(); } }, 15000);
    }
    private void retry() {
        if (closing) return;
        long delay = Math.min(1000L * attempts, 8000);
        if (attempts > 3) device = null; // nach mehreren Fehlschlägen neu suchen
        h.postDelayed(this::scan, delay);
    }
    private final BluetoothGattCallback cb = new BluetoothGattCallback() {
        @Override public void onConnectionStateChange(BluetoothGatt g, int status, int st) {
            h.post(() -> {
                if (g != gatt) { if (st != BluetoothProfile.STATE_CONNECTED) g.close(); else g.disconnect(); return; } // veraltete Verbindung
                if (st == BluetoothProfile.STATE_CONNECTED && status == 0) { g.requestMtu(512); }
                else {
                    Log.i(TAG, "getrennt status=" + status);
                    boolean was = connected; connected = false; tx = null; g.close(); if (gatt == g) gatt = null;
                    synchronized (rxBuf) { rxBuf.reset(); } chunks.clear(); writing = false;
                    state(was ? "Verbindung verloren" : "Verbindung fehlgeschlagen (" + status + ")", false);
                    retry();
                }
            });
        }
        @Override public void onMtuChanged(BluetoothGatt g, int m, int status) { if (g != gatt) return; mtu = status == 0 ? m : 23; g.discoverServices(); }
        @Override public void onServicesDiscovered(BluetoothGatt g, int status) {
            if (g != gatt) return;
            BluetoothGattService s = g.getService(SVC);
            if (s == null) { state("Tesla-Dienst fehlt", false); g.disconnect(); return; }
            tx = s.getCharacteristic(TX);
            BluetoothGattCharacteristic rx = s.getCharacteristic(RX);
            g.setCharacteristicNotification(rx, true);
            BluetoothGattDescriptor d = rx.getDescriptor(CCCD);
            d.setValue(BluetoothGattDescriptor.ENABLE_INDICATION_VALUE);
            g.writeDescriptor(d);
        }
        @Override public void onDescriptorWrite(BluetoothGatt g, BluetoothGattDescriptor d, int status) {
            if (g != gatt) return;
            connected = true; attempts = 0;
            state("Verbunden", true);
        }
        @Override public void onCharacteristicChanged(BluetoothGatt g, BluetoothGattCharacteristic c) {
            if (g != gatt) return;
            final byte[] v = c.getValue().clone();
            h.post(() -> onRx(v));
        }
        @Override public void onCharacteristicWrite(BluetoothGatt g, BluetoothGattCharacteristic c, int status) {
            if (g != gatt) return;
            h.post(() -> { writing = false; if (status != 0) Log.w(TAG, "write status " + status); pump(); });
        }
    };

    private void onRx(byte[] v) {
        synchronized (rxBuf) {
            rxBuf.write(v, 0, v.length);
            while (true) {
                byte[] b = rxBuf.toByteArray();
                if (b.length < 2) return;
                int len = ((b[0] & 0xFF) << 8) | (b[1] & 0xFF);
                if (len > 4096) { rxBuf.reset(); return; }
                if (b.length < 2 + len) return;
                byte[] msg = Arrays.copyOfRange(b, 2, 2 + len);
                rxBuf.reset(); rxBuf.write(b, 2 + len, b.length - 2 - len);
                Log.i(TAG, "RX " + Proto.hex(msg));
                l.onMessage(msg);
            }
        }
    }

    /** Sendet eine Nachricht (mit Längenpräfix, in Stücken). */
    public void send(byte[] msg) {
        Log.i(TAG, "TX " + Proto.hex(msg));
        byte[] framed = new byte[msg.length + 2];
        framed[0] = (byte) (msg.length >> 8); framed[1] = (byte) msg.length;
        System.arraycopy(msg, 0, framed, 2, msg.length);
        int size = Math.max(20, mtu - 3);
        for (int o = 0; o < framed.length; o += size) chunks.add(Arrays.copyOfRange(framed, o, Math.min(framed.length, o + size)));
        h.post(this::pump);
    }
    private void pump() {
        if (writing || !connected || tx == null || gatt == null) return;
        byte[] c = chunks.poll(); if (c == null) return;
        tx.setWriteType(BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT);
        tx.setValue(c);
        writing = gatt.writeCharacteristic(tx);
        if (!writing) { chunks.addFirst(c); h.postDelayed(this::pump, 50); }
    }

    private void state(String s, boolean c) { Log.i(TAG, s); l.onState(s, c); }
}
