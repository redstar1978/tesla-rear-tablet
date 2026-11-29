package fond.app;

import java.io.ByteArrayOutputStream;
import java.util.*;

/** Minimaler Protobuf-Codec (nur was das Tesla-Protokoll braucht). */
public final class Proto {
    private final ByteArrayOutputStream out = new ByteArrayOutputStream();

    public static Proto msg() { return new Proto(); }

    private void varint(long v) {
        while ((v & ~0x7FL) != 0) { out.write((int) ((v & 0x7F) | 0x80)); v >>>= 7; }
        out.write((int) v);
    }
    private void key(int field, int wire) { varint(((long) field << 3) | wire); }

    public Proto u32(int field, long v) { key(field, 0); varint(v); return this; }
    public Proto bool(int field, boolean v) { key(field, 0); varint(v ? 1 : 0); return this; }
    public Proto bytes(int field, byte[] b) { key(field, 2); varint(b.length); out.write(b, 0, b.length); return this; }
    public Proto msg(int field, Proto p) { return bytes(field, p.build()); }
    public Proto empty(int field) { return bytes(field, new byte[0]); }
    public Proto fixed32(int field, long v) {
        key(field, 5);
        for (int i = 0; i < 4; i++) out.write((int) (v >>> (8 * i)) & 0xFF);
        return this;
    }
    public Proto f32(int field, float f) { return fixed32(field, Float.floatToIntBits(f) & 0xFFFFFFFFL); }
    public byte[] build() { return out.toByteArray(); }

    /** Geparste Nachricht: Feldnummer -> Werte (Long für varint/fixed, byte[] für length-delimited). */
    public static final class Msg {
        public final Map<Integer, List<Object>> f = new HashMap<>();
        public boolean has(int n) { return f.containsKey(n); }
        public byte[] bytes(int n) { List<Object> l = f.get(n); return l == null ? null : (byte[]) l.get(0); }
        public Msg sub(int n) { byte[] b = bytes(n); return b == null ? null : parse(b); }
        public long num(int n, long def) { List<Object> l = f.get(n); return l == null ? def : (Long) l.get(0); }
        public float flt(int n, float def) { List<Object> l = f.get(n); return l == null ? def : Float.intBitsToFloat((int) (long) (Long) l.get(0)); }
        public List<Object> all(int n) { List<Object> l = f.get(n); return l == null ? Collections.emptyList() : l; }
    }

    public static Msg parse(byte[] b) {
        Msg m = new Msg();
        int[] p = {0};
        while (p[0] < b.length) {
            long k = readVarint(b, p);
            int field = (int) (k >>> 3), wire = (int) (k & 7);
            Object v;
            switch (wire) {
                case 0: v = readVarint(b, p); break;
                case 1: { long x = 0; for (int i = 0; i < 8; i++) x |= (b[p[0] + i] & 0xFFL) << (8 * i); p[0] += 8; v = x; break; }
                case 2: { int len = (int) readVarint(b, p); v = Arrays.copyOfRange(b, p[0], p[0] + len); p[0] += len; break; }
                case 5: { long x = 0; for (int i = 0; i < 4; i++) x |= (b[p[0] + i] & 0xFFL) << (8 * i); p[0] += 4; v = x; break; }
                default: throw new IllegalArgumentException("wire type " + wire);
            }
            m.f.computeIfAbsent(field, z -> new ArrayList<>()).add(v);
        }
        return m;
    }

    private static long readVarint(byte[] b, int[] p) {
        long r = 0; int s = 0;
        while (true) { int x = b[p[0]++] & 0xFF; r |= (long) (x & 0x7F) << s; if ((x & 0x80) == 0) return r; s += 7; }
    }

    public static String hex(byte[] b) { if (b == null) return "null"; StringBuilder sb = new StringBuilder(); for (byte x : b) sb.append(String.format("%02x", x)); return sb.toString(); }
    public static byte[] unhex(String s) { byte[] r = new byte[s.length() / 2]; for (int i = 0; i < r.length; i++) r[i] = (byte) Integer.parseInt(s.substring(2 * i, 2 * i + 2), 16); return r; }
}
