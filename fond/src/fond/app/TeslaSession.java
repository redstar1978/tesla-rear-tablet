package fond.app;

import java.io.ByteArrayOutputStream;
import java.math.BigInteger;
import java.security.*;
import java.security.interfaces.*;
import java.security.spec.*;
import java.util.*;
import javax.crypto.*;
import javax.crypto.spec.*;

/** Teslas Fahrzeug-Befehlsprotokoll (pkg/protocol/protocol.md): Handshake + AES-GCM-Befehle. */
public final class TeslaSession {
    public static final int DOMAIN_VCSEC = 2, DOMAIN_INFOTAINMENT = 3;
    static final int SIG_AES_GCM_PERSONALIZED = 5, SIG_HMAC = 6, SIG_AES_GCM_RESPONSE = 9;
    static final int TAG_SIGNATURE_TYPE = 0, TAG_DOMAIN = 1, TAG_PERSONALIZATION = 2, TAG_EPOCH = 3,
            TAG_EXPIRES_AT = 4, TAG_COUNTER = 5, TAG_CHALLENGE = 6, TAG_FLAGS = 7, TAG_REQUEST_HASH = 8, TAG_FAULT = 9;
    public static final int FLAG_ENCRYPT_RESPONSE = 1 << 1;

    private final String vin;
    private final KeyPair key;
    private final byte[] routing = rnd(16);
    private final SecureRandom rng = new SecureRandom();

    /** Zustand einer Domäne nach dem Handshake. */
    public static final class Domain {
        public final int id;
        byte[] k, epoch, lastUuid;
        long counter, clockTime, localMillis;
        boolean ready;
        Domain(int id) { this.id = id; }
        public boolean ready() { return ready; }
    }
    public final Domain vcsec = new Domain(DOMAIN_VCSEC), infotainment = new Domain(DOMAIN_INFOTAINMENT);

    public TeslaSession(String vin, KeyPair key) { this.vin = vin; this.key = key; }

    // ── Schlüssel ─────────────────────────────────────────────────────────
    public static KeyPair newKey() throws GeneralSecurityException {
        KeyPairGenerator g = KeyPairGenerator.getInstance("EC");
        g.initialize(new ECGenParameterSpec("secp256r1"));
        return g.generateKeyPair();
    }
    public static KeyPair loadKey(byte[] pkcs8, byte[] x509) throws GeneralSecurityException {
        KeyFactory f = KeyFactory.getInstance("EC");
        return new KeyPair(f.generatePublic(new X509EncodedKeySpec(x509)), f.generatePrivate(new PKCS8EncodedKeySpec(pkcs8)));
    }
    public static byte[] encodePublic(ECPublicKey p) {
        byte[] r = new byte[65]; r[0] = 4;
        put32(p.getW().getAffineX(), r, 1); put32(p.getW().getAffineY(), r, 33);
        return r;
    }
    public byte[] publicKey() { return encodePublic((ECPublicKey) key.getPublic()); }
    public static String publicPem(KeyPair kp) {
        String b = Base64.getMimeEncoder(64, "\n".getBytes()).encodeToString(kp.getPublic().getEncoded());
        return "-----BEGIN PUBLIC KEY-----\n" + b + "\n-----END PUBLIC KEY-----\n";
    }
    private static void put32(BigInteger v, byte[] dst, int off) {
        byte[] b = v.toByteArray();
        int n = Math.min(b.length, 32);
        System.arraycopy(b, b.length - n, dst, off + 32 - n, n);
    }
    ECPublicKey decodePublic(byte[] p) throws GeneralSecurityException {
        if (p.length != 65 || p[0] != 4) throw new GeneralSecurityException("Fahrzeugschlüssel ungültig");
        ECParameterSpec params = ((ECPublicKey) key.getPublic()).getParams();
        ECPoint w = new ECPoint(new BigInteger(1, Arrays.copyOfRange(p, 1, 33)), new BigInteger(1, Arrays.copyOfRange(p, 33, 65)));
        return (ECPublicKey) KeyFactory.getInstance("EC").generatePublic(new ECPublicKeySpec(w, params));
    }
    /** K = SHA1(Sx)[:16] */
    public byte[] sharedKey(byte[] vehiclePub) throws GeneralSecurityException {
        KeyAgreement ka = KeyAgreement.getInstance("ECDH");
        ka.init(key.getPrivate());
        ka.doPhase(decodePublic(vehiclePub), true);
        byte[] sx = ka.generateSecret();
        return Arrays.copyOf(MessageDigest.getInstance("SHA-1").digest(sx), 16);
    }

    // ── Metadaten (TLV, nach Tag sortiert, 0xFF am Ende) ─────────────────
    static final class Meta {
        final TreeMap<Integer, byte[]> m = new TreeMap<>();
        Meta b(int tag, byte[] v) { m.put(tag, v); return this; }
        Meta u8(int tag, int v) { return b(tag, new byte[]{(byte) v}); }
        Meta u32(int tag, long v) { return b(tag, new byte[]{(byte) (v >>> 24), (byte) (v >>> 16), (byte) (v >>> 8), (byte) v}); }
        byte[] build() {
            ByteArrayOutputStream o = new ByteArrayOutputStream();
            for (Map.Entry<Integer, byte[]> e : m.entrySet()) { o.write(e.getKey()); o.write(e.getValue().length); o.write(e.getValue(), 0, e.getValue().length); }
            o.write(0xFF);
            return o.toByteArray();
        }
    }

    static byte[] hmac(byte[] k, byte[]... parts) throws GeneralSecurityException {
        Mac mac = Mac.getInstance("HmacSHA256"); mac.init(new SecretKeySpec(k, "HmacSHA256"));
        for (byte[] p : parts) mac.update(p);
        return mac.doFinal();
    }
    static byte[] sha256(byte[] b) throws GeneralSecurityException { return MessageDigest.getInstance("SHA-256").digest(b); }
    static byte[] rnd(int n) { byte[] b = new byte[n]; new SecureRandom().nextBytes(b); return b; }

    // ── Nachrichten ──────────────────────────────────────────────────────
    private Proto routable(int domain, byte[] uuid) {
        return Proto.msg().msg(6, Proto.msg().u32(1, domain)).msg(7, Proto.msg().bytes(2, routing)).bytes(51, uuid);
    }

    /** Handshake-Anfrage an eine Domäne. */
    public byte[] sessionInfoRequest(Domain d) {
        d.lastUuid = rnd(16);
        return routable(d.id, d.lastUuid).msg(14, Proto.msg().bytes(1, publicKey())).build();
    }

    /** Unsignierte VCSEC-Nachricht (z.B. Schlüssel-Anfrage). */
    public byte[] unsignedVcsec(byte[] payload) { return routable(DOMAIN_VCSEC, rnd(16)).bytes(10, payload).build(); }

    /** Verarbeitet eine Antwort mit session_info; true, wenn die Domäne danach bereit ist. */
    public boolean acceptSessionInfo(Domain d, Proto.Msg resp) throws GeneralSecurityException {
        byte[] si = resp.bytes(15);
        if (si == null) return false;
        Proto.Msg info = Proto.parse(si);
        if (info.num(5, 0) == 1) throw new GeneralSecurityException("Schlüssel ist im Auto nicht freigegeben");
        byte[] k = sharedKey(info.bytes(2));
        Proto.Msg sig = resp.sub(13);
        Proto.Msg tagMsg = sig == null ? null : sig.sub(6);
        if (tagMsg == null) throw new GeneralSecurityException("Session-Info ohne Prüfsumme");
        byte[] challenge = resp.bytes(50) != null ? resp.bytes(50) : d.lastUuid;
        byte[] meta = new Meta().u8(TAG_SIGNATURE_TYPE, SIG_HMAC).b(TAG_PERSONALIZATION, vin.getBytes()).b(TAG_CHALLENGE, challenge).build();
        byte[] expect = hmac(hmac(k, "session info".getBytes()), meta, si);
        if (!MessageDigest.isEqual(expect, tagMsg.bytes(1))) throw new GeneralSecurityException("Session-Info-Prüfsumme falsch");
        long counter = info.num(1, 0);
        byte[] epoch = info.bytes(3);
        if (d.ready && Arrays.equals(epoch, d.epoch)) counter = Math.max(counter, d.counter);
        d.k = k; d.epoch = epoch; d.counter = counter; d.clockTime = info.num(4, 0);
        d.localMillis = System.currentTimeMillis(); d.ready = true;
        return true;
    }

    /** Request-Hash für die Antwort-Entschlüsselung. */
    public static final class Sent { public byte[] bytes, requestHash, uuid; public Domain domain; }

    /** Verschlüsselter Befehl (AES-GCM personalisiert). */
    public Sent command(Domain d, byte[] plaintext, int flags) throws GeneralSecurityException {
        if (!d.ready) throw new GeneralSecurityException("kein Handshake");
        d.counter++;
        long expires = d.clockTime + (System.currentTimeMillis() - d.localMillis) / 1000 + 15;
        Meta meta = new Meta().u8(TAG_SIGNATURE_TYPE, SIG_AES_GCM_PERSONALIZED).u8(TAG_DOMAIN, d.id)
                .b(TAG_PERSONALIZATION, vin.getBytes()).b(TAG_EPOCH, d.epoch).u32(TAG_EXPIRES_AT, expires).u32(TAG_COUNTER, d.counter);
        if (flags != 0) meta.u32(TAG_FLAGS, flags);
        byte[] nonce = new byte[12]; rng.nextBytes(nonce);
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(d.k, "AES"), new GCMParameterSpec(128, nonce));
        c.updateAAD(sha256(meta.build()));
        byte[] ct = c.doFinal(plaintext);
        byte[] body = Arrays.copyOf(ct, ct.length - 16), tag = Arrays.copyOfRange(ct, ct.length - 16, ct.length);
        Proto gcm = Proto.msg().bytes(1, d.epoch).bytes(2, nonce).u32(3, d.counter).fixed32(4, expires).bytes(5, tag);
        Proto sigData = Proto.msg().msg(1, Proto.msg().bytes(1, publicKey())).msg(5, gcm);
        Sent s = new Sent();
        s.uuid = rnd(16); s.domain = d;
        Proto r = routable(d.id, s.uuid).bytes(10, body).msg(13, sigData);
        if (flags != 0) r.u32(52, flags);
        s.bytes = r.build();
        s.requestHash = new byte[17]; s.requestHash[0] = SIG_AES_GCM_PERSONALIZED; System.arraycopy(tag, 0, s.requestHash, 1, 16);
        return s;
    }

    /** Fehlercode der Protokollschicht (0 = ok). */
    public static long fault(Proto.Msg resp) { Proto.Msg st = resp.sub(12); return st == null ? 0 : st.num(2, 0); }

    /** Nutzdaten einer Antwort (entschlüsselt, falls verschlüsselt). */
    public byte[] payload(Sent req, Proto.Msg resp) throws GeneralSecurityException {
        byte[] p = resp.bytes(10);
        Proto.Msg sig = resp.sub(13);
        Proto.Msg enc = sig == null ? null : sig.sub(9);
        if (p == null || enc == null) return p;
        Domain d = req.domain;
        Meta meta = new Meta().u8(TAG_SIGNATURE_TYPE, SIG_AES_GCM_RESPONSE).u8(TAG_DOMAIN, d.id)
                .b(TAG_PERSONALIZATION, vin.getBytes()).u32(TAG_COUNTER, enc.num(2, 0))
                .u32(TAG_FLAGS, resp.num(52, 0)).b(TAG_REQUEST_HASH, req.requestHash).u32(TAG_FAULT, fault(resp));
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(Cipher.DECRYPT_MODE, new SecretKeySpec(d.k, "AES"), new GCMParameterSpec(128, enc.bytes(1)));
        c.updateAAD(sha256(meta.build()));
        byte[] tag = enc.bytes(3);
        byte[] all = Arrays.copyOf(p, p.length + tag.length); System.arraycopy(tag, 0, all, p.length, tag.length);
        return c.doFinal(all);
    }

    // Test-Hilfen
    static byte[] metaForTest(int domain, String vin, byte[] epoch, long expires, long counter, int flags) {
        Meta m = new Meta().u8(TAG_SIGNATURE_TYPE, SIG_AES_GCM_PERSONALIZED).u8(TAG_DOMAIN, domain).b(TAG_PERSONALIZATION, vin.getBytes())
                .b(TAG_EPOCH, epoch).u32(TAG_EXPIRES_AT, expires).u32(TAG_COUNTER, counter);
        if (flags != 0) m.u32(TAG_FLAGS, flags);
        return m.build();
    }
}
