package com.buscard.applet;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.math.BigInteger;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import javacard.security.KeyPair;
import javacard.security.RSAPrivateCrtKey;
import javax.crypto.Cipher;
import javax.crypto.spec.SecretKeySpec;

/** White-box view of a card's memory, the way someone with a chip dump would see it. */
final class CardInternals {

    final CardFixture f;
    private final BusCardApplet applet;

    private CardInternals(CardFixture f) throws Exception {
        this.f = f;
        // SimulatorRuntime keeps the installed applet; reach it through the protected getApplet(AID).
        Object runtime = runtimeOf(f.sim);
        java.lang.reflect.Method m = com.licel.jcardsim.base.SimulatorRuntime.class
                .getDeclaredMethod("getApplet", javacard.framework.AID.class);
        m.setAccessible(true);
        applet = (BusCardApplet) m.invoke(runtime, CardFixture.APPLET_AID);
    }

    static CardInternals active() throws Exception {
        return new CardInternals(CardFixture.active());
    }

    private static Object runtimeOf(Object sim) throws Exception {
        for (Class<?> c = sim.getClass(); c != null; c = c.getSuperclass()) {
            for (Field field : c.getDeclaredFields()) {
                if (com.licel.jcardsim.base.SimulatorRuntime.class.isAssignableFrom(field.getType())) {
                    field.setAccessible(true);
                    return field.get(sim);
                }
            }
        }
        throw new IllegalStateException("no runtime");
    }

    byte[] field(String name) throws Exception {
        Field field = BusCardApplet.class.getDeclaredField(name);
        field.setAccessible(true);
        return (byte[]) field.get(applet);
    }

    List<byte[]> byteArrays() throws Exception {
        List<byte[]> out = new ArrayList<>();
        for (Field field : BusCardApplet.class.getDeclaredFields()) {
            if (field.getType() == byte[].class && !Modifier.isStatic(field.getModifiers())) {
                field.setAccessible(true);
                out.add((byte[]) field.get(applet));
            }
        }
        return out;
    }

    /** The CRT components p, q, dp, dq, qInv and the derived private exponent d. */
    List<byte[]> privateKeyParts() throws Exception {
        Field field = BusCardApplet.class.getDeclaredField("cardKeyPair");
        field.setAccessible(true);
        RSAPrivateCrtKey k = (RSAPrivateCrtKey) ((KeyPair) field.get(applet)).getPrivate();
        List<byte[]> parts = new ArrayList<>();
        byte[] b = new byte[128];
        parts.add(Arrays.copyOf(b, k.getP(b, (short) 0)));
        parts.add(Arrays.copyOf(b, k.getQ(b, (short) 0)));
        parts.add(Arrays.copyOf(b, k.getDP1(b, (short) 0)));
        parts.add(Arrays.copyOf(b, k.getDQ1(b, (short) 0)));
        parts.add(Arrays.copyOf(b, k.getPQ(b, (short) 0)));
        BigInteger one = BigInteger.ONE;
        BigInteger phi = new BigInteger(1, parts.get(0)).subtract(one)
                .multiply(new BigInteger(1, parts.get(1)).subtract(one));
        BigInteger d = BigInteger.valueOf(65537).modInverse(phi);
        parts.add(d.toByteArray());
        return parts;
    }

    static byte[] unwrap(String pin, byte[] salt, byte[] wrapped) throws Exception {
        MessageDigest sha = MessageDigest.getInstance("SHA-256");
        sha.update(pin.getBytes());
        byte[] kek = Arrays.copyOf(sha.digest(salt), 16);
        Cipher c = Cipher.getInstance("AES/ECB/NoPadding");
        c.init(Cipher.DECRYPT_MODE, new SecretKeySpec(kek, "AES"));
        return c.doFinal(wrapped);
    }

    static boolean contains(byte[] haystack, byte[] needle) {
        for (int i = 0; i + needle.length <= haystack.length; i++) {
            if (Arrays.equals(haystack, i, i + needle.length, needle, 0, needle.length)) {
                return true;
            }
        }
        return false;
    }
}
