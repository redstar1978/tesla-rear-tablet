import fond.app.*;
import java.security.*;
import java.security.spec.*;
import java.math.BigInteger;
import java.security.interfaces.*;

public class VectorTest {
    static void check(String name, String got, String want) {
        System.out.println((got.equals(want) ? "OK   " : "FAIL ") + name + (got.equals(want) ? "" : "\n  got  " + got + "\n  want " + want));
    }
    public static void main(String[] a) throws Exception {
        // Client-Testschlüssel aus protocol.md
        BigInteger c = new BigInteger("2538CDC29A97C19C1E99A637D6CF4F8C970C118B56EDE1E6323E6D162C4B30DB", 16);
        AlgorithmParameters ap = AlgorithmParameters.getInstance("EC"); ap.init(new ECGenParameterSpec("secp256r1"));
        ECParameterSpec ps = ap.getParameterSpec(ECParameterSpec.class);
        KeyFactory kf = KeyFactory.getInstance("EC");
        ECPoint C = new ECPoint(new BigInteger("B2B6BC68C2DA0665CE656815594996C62394EDD8BEA905FE781A754FE6A845A7", 16),
                                new BigInteger("14330902F225E9269D466E05B349981FDA9D85CC23C6FB444AA73B629105DC6E", 16));
        KeyPair kp = new KeyPair(kf.generatePublic(new ECPublicKeySpec(C, ps)), kf.generatePrivate(new ECPrivateKeySpec(c, ps)));
        TeslaSession s = new TeslaSession("5YJ30123456789ABC", kp);
        check("ENCODE_PUBLIC(C)", Proto.hex(s.publicKey()), "04b2b6bc68c2da0665ce656815594996c62394edd8bea905fe781a754fe6a845a714330902f225e9269d466e05b349981fda9d85cc23c6fb444aa73b629105dc6e");
        byte[] V = Proto.unhex("04c7a1f47138486aa4729971494878d33b1a24e39571f748a6e16c5955b3d877d3a6aaa0e955166474af5d32c410f439a2234137ad1bb085fd4e8813c958f11d97");
        check("K", Proto.hex(s.sharedKey(V)), "1b2fce19967b79db696f909cff89ea9a");
        // Session-Info-Antwort aus protocol.md verifizieren
        byte[] si = Proto.unhex("0806124104c7a1f47138486aa4729971494878d33b1a24e39571f748a6e16c5955b3d877d3a6aaa0e955166474af5d32c410f439a2234137ad1bb085fd4e8813c958f11d971a104c463f9cc0d3d26906e982ed224adde6255a0a0000");
        byte[] uuid = Proto.unhex("1588d5a30eabc6f8fc9a951b11f6fd11");
        byte[] resp = Proto.msg().msg(13, Proto.msg().msg(6, Proto.msg().bytes(1, Proto.unhex("996c1fe38331be138f8039c194b14db2198846ed7d8251e6749284d7b32ea002"))))
                .bytes(15, si).bytes(50, uuid).build();
        boolean ok = s.acceptSessionInfo(s.infotainment, Proto.parse(resp));
        check("Session-Info-HMAC", String.valueOf(ok), "true");
        check("counter/clock", s.infotainment.ready() + "", "true");
        // Metadaten des HVAC-Beispiels
        byte[] meta = Proto.unhex("000105010103021135594a333031323334353637383941424303104c463f9cc0d3d26906e982ed224adde6040400000a5f050400000007070400000002ff");
        java.lang.reflect.Method m = TeslaSession.class.getDeclaredMethod("metaForTest", int.class, String.class, byte[].class, long.class, long.class, int.class);
        m.setAccessible(true);
        byte[] got = (byte[]) m.invoke(null, 3, "5YJ30123456789ABC", Proto.unhex("4c463f9cc0d3d26906e982ed224adde6"), 2655L, 7L, 2);
        check("Metadaten", Proto.hex(got), Proto.hex(meta));
        // HVAC-on Protobuf
        byte[] hvac = Proto.msg().msg(2, Proto.msg().msg(10, Proto.msg().bool(1, true))).build();
        check("HVAC-on protobuf", Proto.hex(hvac), "120452020801");
        // Verschlüsselung + Gegenprobe (Entschlüsseln mit K und AAD)
        TeslaSession.Sent sent = s.command(s.infotainment, hvac, TeslaSession.FLAG_ENCRYPT_RESPONSE);
        Proto.Msg r = Proto.parse(sent.bytes);
        Proto.Msg g = r.sub(13).sub(5);
        System.out.println("     counter=" + g.num(3, -1) + " expires=" + g.num(4, -1) + " flags=" + r.num(52, 0) + " domain=" + r.sub(6).num(1, -1));
        javax.crypto.Cipher ci = javax.crypto.Cipher.getInstance("AES/GCM/NoPadding");
        ci.init(javax.crypto.Cipher.DECRYPT_MODE, new javax.crypto.spec.SecretKeySpec(Proto.unhex("1b2fce19967b79db696f909cff89ea9a"), "AES"), new javax.crypto.spec.GCMParameterSpec(128, g.bytes(2)));
        byte[] meta2 = (byte[]) m.invoke(null, 3, "5YJ30123456789ABC", Proto.unhex("4c463f9cc0d3d26906e982ed224adde6"), g.num(4, 0), g.num(3, 0), 2);
        ci.updateAAD(MessageDigest.getInstance("SHA-256").digest(meta2));
        byte[] body = r.bytes(10), tag = g.bytes(5), all = java.util.Arrays.copyOf(body, body.length + 16);
        System.arraycopy(tag, 0, all, body.length, 16);
        check("AES-GCM Rundreise", Proto.hex(ci.doFinal(all)), "120452020801");
    }
}
