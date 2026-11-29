package fond.app;

import android.content.Context;
import android.util.Log;
import java.io.*;
import java.security.*;
import java.util.*;
import java.util.concurrent.*;

/** Fahrzeug-Schicht: Schlüssel, Handshake, Befehle, Zustand. Alle Aufrufe blockierend → nur im Hintergrund nutzen. */
public final class Car implements BleLink.Listener {
    static final String TAG = "FondCar";
    public static final int SEAT_FL = 7, SEAT_FR = 8, SEAT_RL = 9, SEAT_RC = 11, SEAT_RR = 12;
    public static final int LVL_OFF = 2, LVL_LOW = 3, LVL_MED = 4, LVL_HIGH = 5;

    public interface UI { void status(String s, boolean ok); }

    public static final class Climate {
        public float inside = Float.NaN, outside = Float.NaN, driverSet = Float.NaN, passengerSet = Float.NaN;
        public boolean on, steering; public int fan = -1;
        public int fl = -1, fr = -1, rl = -1, rr = -1, rc = -1;
        public String title = "", artist = "", album = "", station = "", source = ""; public int elapsed = -1, duration = -1; public long at; public int keeper = -1; public boolean driving; /* Gang R, N oder D */ /* 0 aus, 1 halten, 2 Hund, 3 Camping */ public float volume = Float.NaN, volumeMax = Float.NaN, volumeStep = Float.NaN; public int playback = -1;
    }

    final String vin; final Context ctx; volatile UI ui;
    final TeslaSession s; final BleLink ble;
    private final LinkedBlockingQueue<Proto.Msg> inbox = new LinkedBlockingQueue<>();
    private final Object lock = new Object();
    public final File pubFile;

    public Car(Context ctx, String vin, UI ui) throws Exception {
        this.ctx = ctx; this.vin = vin; this.ui = ui;
        File dir = ctx.getFilesDir();
        File priv = new File(dir, "key.pk8"), pub = new File(dir, "key.x509");
        pubFile = new File(dir, "public.pem");
        KeyPair kp;
        if (priv.exists() && pub.exists()) kp = TeslaSession.loadKey(read(priv), read(pub));
        else { kp = TeslaSession.newKey(); write(priv, kp.getPrivate().getEncoded()); write(pub, kp.getPublic().getEncoded()); }
        write(pubFile, TeslaSession.publicPem(kp).getBytes());
        s = new TeslaSession(vin, kp);
        Log.i(TAG, "Öffentlicher Schlüssel:\n" + TeslaSession.publicPem(kp));
        ble = new BleLink(ctx, vin, this);
    }
    static byte[] read(File f) throws IOException { byte[] b = new byte[(int) f.length()]; try (FileInputStream in = new FileInputStream(f)) { int o = 0; while (o < b.length) o += in.read(b, o, b.length - o); } return b; }
    static void write(File f, byte[] b) throws IOException { try (FileOutputStream o = new FileOutputStream(f)) { o.write(b); } }

    public void start() { ble.start(); }
    public void stop() { ble.close(); }
    public boolean linked() { return ble.connected(); }

    @Override public void onState(String st, boolean connected) {
        if (!connected) { s.infotainment.ready = false; s.vcsec.ready = false; }
        ui.status(st, connected);
    }
    @Override public void onMessage(byte[] msg) {
        try { inbox.add(Proto.parse(msg)); } catch (Exception e) { Log.w(TAG, "unlesbar (" + e.getMessage() + "): " + Proto.hex(msg)); }
    }

    private Proto.Msg await(byte[] uuid, int domain, long ms) throws InterruptedException {
        long end = System.currentTimeMillis() + ms;
        while (true) {
            long left = end - System.currentTimeMillis();
            if (left <= 0) return null;
            Proto.Msg m = inbox.poll(left, TimeUnit.MILLISECONDS);
            if (m == null) return null;
            byte[] ru = m.bytes(50);
            Proto.Msg from = m.sub(7);
            long dom = from == null ? -1 : from.num(1, -1);
            if (ru != null ? Arrays.equals(ru, uuid) : dom == domain) return m;
        }
    }

    /** Handshake mit einer Domäne. */
    private void handshake(TeslaSession.Domain d) throws Exception {
        for (int i = 0; i < 3; i++) {
            inbox.clear();
            byte[] req = s.sessionInfoRequest(d);
            ble.send(req);
            Proto.Msg r = await(d.lastUuid, d.id, 6000);
            if (r == null) continue;
            long f = TeslaSession.fault(r);
            if (r.has(15) && s.acceptSessionInfo(d, r)) { Log.i(TAG, "Handshake ok, Domäne " + d.id); return; }
            if (f != 0) throw new Exception(faultText(f));
        }
        throw new Exception("Keine Antwort vom Auto (Handshake)");
    }

    /** Sendet einen Infotainment-Befehl, liefert CarServer.Response. */
    public Proto.Msg infotainment(byte[] action) throws Exception {
        synchronized (lock) {
            if (!ble.connected()) throw new Exception("Nicht verbunden");
            TeslaSession.Domain d = s.infotainment;
            for (int attempt = 0; attempt < 3; attempt++) {
                if (!d.ready()) handshake(d);
                inbox.clear();
                TeslaSession.Sent sent = s.command(d, action, TeslaSession.FLAG_ENCRYPT_RESPONSE);
                ble.send(sent.bytes);
                Proto.Msg r = await(sent.uuid, d.id, 8000);
                if (r == null) { d.ready = false; continue; }
                long f = TeslaSession.fault(r);
                if (f != 0) {
                    if (r.has(15)) { try { s.acceptSessionInfo(d, r); } catch (Exception e) { d.ready = false; } }
                    else d.ready = false;
                    if (f == 5 || f == 15 || f == 17 || f == 1 || f == 2 || f == 6) continue; // Sync-/Busy-Fehler → erneut
                    throw new Exception(faultText(f));
                }
                byte[] p = s.payload(sent, r);
                Proto.Msg resp = p == null ? new Proto.Msg() : Proto.parse(p);
                Proto.Msg st = resp.sub(1);
                if (st != null && st.num(1, 0) != 0) {
                    Proto.Msg why = st.sub(2);
                    throw new Exception("Auto meldet: " + (why != null && why.bytes(1) != null ? new String(why.bytes(1)) : "Fehler"));
                }
                return resp;
            }
            throw new Exception("Auto antwortet nicht");
        }
    }

    static String faultText(long f) {
        switch ((int) f) {
            case 3: return "Schlüssel des Tablets ist im Auto nicht freigegeben";
            case 21: return "Mobiler Zugriff ist im Auto deaktiviert";
            case 1: return "Auto beschäftigt";
            case 2: return "Zeitüberschreitung im Auto";
            default: return "Protokollfehler " + f;
        }
    }

    // ── Befehle ─────────────────────────────────────────────────────────
    static String str(Proto.Msg m, int f) { try { byte[] b = m.bytes(f); return b == null ? "" : new String(b, "UTF-8"); } catch (Exception e) { return ""; } }
    static byte[] vehicleAction(int field, Proto inner) { return Proto.msg().msg(2, Proto.msg().msg(field, inner)).build(); }

    public void seatHeater(int seat, int level) throws Exception {
        infotainment(vehicleAction(36, Proto.msg().msg(1, Proto.msg().empty(level).empty(seat))));
    }
    public void climate(boolean on) throws Exception { infotainment(vehicleAction(10, Proto.msg().bool(1, on))); }
    /** Klimamodus: 0 aus, 1 halten, 2 Hund, 3 Camping. */
    public void keeper(int mode) throws Exception { infotainment(vehicleAction(44, Proto.msg().u32(1, mode))); }
    public void steeringHeater(boolean on) throws Exception { infotainment(vehicleAction(13, Proto.msg().bool(1, on))); }
    public void temps(float driver, float passenger) throws Exception {
        infotainment(vehicleAction(14, Proto.msg().f32(6, driver).f32(7, passenger).msg(5, Proto.msg().empty(3))));
    }
    public void mediaToggle() throws Exception { infotainment(vehicleAction(15, Proto.msg())); }
    /** Play/Pause; aus „Gestoppt“ (Status 0) heraus ignoriert das Auto Play – dann über „nächster Titel“ neu starten. */
    public boolean playPause(int status) throws Exception {
        mediaToggle();
        if (status != 0) return false;
        Thread.sleep(2500);
        if (climate().playback == 0) { mediaNext(); return true; }
        return false;
    }
    public void mediaNext() throws Exception { infotainment(vehicleAction(19, Proto.msg())); }
    public void mediaPrev() throws Exception { infotainment(vehicleAction(20, Proto.msg())); }
    /** Lautstärke relativ ändern (sint32, ZigZag-kodiert). */
    public void volumeAbs(float v) throws Exception { infotainment(vehicleAction(16, Proto.msg().f32(3, v))); }
    public void volume(int delta) throws Exception { infotainment(vehicleAction(16, Proto.msg().u32(1, (delta << 1) ^ (delta >> 31)))); }

    /** Teil des Fahrzeugzustands abfragen (VehicleData), null bei Fehler. Einzelabfragen, weil große Antworten über BLE scheitern (Fehler 25). */
    private Proto.Msg part(int getField) {
        try { Proto.Msg r = infotainment(vehicleAction(1, Proto.msg().empty(getField))); return r.sub(2); }
        catch (Exception e) { Log.w(TAG, "Zustand " + getField + ": " + e.getMessage()); return null; }
    }
    public Climate climate() throws Exception {
        Climate c = new Climate();
        // Klima zuerst und ohne Abfangen: scheitert das, ist die Verbindung gestört
        Proto.Msg vdc = infotainment(vehicleAction(1, Proto.msg().empty(3))).sub(2);
        Proto.Msg cs = vdc == null ? null : vdc.sub(4);
        Proto.Msg vdm = part(15), ms = vdm == null ? null : vdm.sub(20);
        if (ms != null) {
            c.artist = str(ms, 3); c.title = str(ms, 4);
            c.volume = ms.flt(5, Float.NaN); c.volumeStep = ms.flt(6, Float.NaN); c.volumeMax = ms.flt(7, Float.NaN); c.playback = (int) ms.num(9, -1);
            Log.i(TAG, "Medien: " + c.title + " vol=" + c.volume + " status=" + c.playback);
        }
        Proto.Msg vdd = part(16), md = vdd == null ? null : vdd.sub(21);
        if (md != null) {
            c.duration = (int) md.num(2, -1); c.elapsed = (int) md.num(3, -1);
            c.source = str(md, 4); c.album = str(md, 5); c.station = str(md, 6);
        }
        c.at = System.currentTimeMillis();
        Proto.Msg vds = part(4), ds = vds == null ? null : vds.sub(5), sh = ds == null ? null : ds.sub(1);
        c.driving = sh != null && (sh.has(3) || sh.has(4) || sh.has(5));   // R, N, D → in Fahrt
        if (cs == null) return c;
        c.inside = cs.flt(101, Float.NaN); c.outside = cs.flt(102, Float.NaN);
        c.driverSet = cs.flt(103, Float.NaN); c.passengerSet = cs.flt(104, Float.NaN);
        c.fan = (int) cs.num(109, -1); c.on = cs.num(110, 0) != 0;
        c.fl = (int) cs.num(113, -1); c.fr = (int) cs.num(114, -1);
        c.rl = (int) cs.num(115, -1); c.rr = (int) cs.num(116, -1); c.rc = (int) cs.num(117, -1);
        c.steering = cs.num(125, 0) != 0;
        Proto.Msg km = cs.sub(30);
        if (km != null) c.keeper = km.has(3) ? 1 : km.has(4) ? 2 : km.has(5) ? 3 : 0;
        return c;
    }
}
