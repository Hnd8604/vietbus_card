package com.buscard.applet;

import javacard.framework.APDU;
import javacard.framework.ISO7816;
import javacard.framework.ISOException;
import javacard.framework.JCSystem;
import javacard.framework.Util;
import javacardx.crypto.Cipher;

/**
 * Encrypted passenger data: READ_PROFILE, UPDATE_PROFILE, READ_PHOTO, WRITE_PHOTO. All require the PIN; data is
 * AES-CBC encrypted with the DEK unwrapped by {@link PinCommands#verifyPin}.
 */
final class ProfileCommands implements AppletConstants {

    private ProfileCommands() {
    }

    static void readProfile(BusCardApplet a, APDU apdu) {
        a.requirePin();
        byte[] buf = apdu.getBuffer();
        short profileLen = a.profileLen;
        if (profileLen == 0) {
            apdu.setOutgoingAndSend((short) 0, (short) 0);
            return;
        }
        short padded = padTo16(profileLen);
        a.aesCbc.init(a.dek, Cipher.MODE_DECRYPT, a.profileIv, (short) 0, (short) 16);
        a.aesCbc.doFinal(a.profileCt, (short) 0, padded, a.scratch, S_DATA);
        Util.arrayCopyNonAtomic(a.scratch, S_DATA, buf, (short) 0, profileLen);
        Util.arrayFillNonAtomic(a.scratch, S_DATA, padded, (byte) 0);
        apdu.setOutgoingAndSend((short) 0, profileLen);
    }

    /** Data: opaque profile blob (host-defined TLV), 1..192 bytes. */
    static void updateProfile(BusCardApplet a, APDU apdu) {
        a.requirePin();
        byte[] buf = apdu.getBuffer();
        short len = BusCardApplet.receive(apdu);
        if (len == 0 || len > PROFILE_MAX) {
            ISOException.throwIt(ISO7816.SW_WRONG_LENGTH);
        }
        byte[] scratch = a.scratch;
        short padded = padTo16(len);
        Util.arrayCopyNonAtomic(buf, ISO7816.OFFSET_CDATA, scratch, S_DATA, len);
        Util.arrayFillNonAtomic(scratch, (short) (S_DATA + len), (short) (padded - len), (byte) 0);
        a.rng.generateData(scratch, S_KEY, (short) 16);
        a.aesCbc.init(a.dek, Cipher.MODE_ENCRYPT, scratch, S_KEY, (short) 16);
        a.aesCbc.doFinal(scratch, S_DATA, padded, scratch, S_DATA);
        JCSystem.beginTransaction();
        Util.arrayCopy(scratch, S_KEY, a.profileIv, (short) 0, (short) 16);
        Util.arrayCopy(scratch, S_DATA, a.profileCt, (short) 0, padded);
        a.profileLen = len;
        JCSystem.commitTransaction();
    }

    /** P1P2 = chunk index. Returns up to 224 decrypted bytes. */
    static void readPhoto(BusCardApplet a, APDU apdu) {
        a.requirePin();
        byte[] buf = apdu.getBuffer();
        short index = Util.getShort(buf, ISO7816.OFFSET_P1);
        if (index < 0 || index >= PHOTO_CHUNKS) {
            ISOException.throwIt(ISO7816.SW_INCORRECT_P1P2);
        }
        short off = (short) (index * PHOTO_CHUNK);
        if (off >= a.photoLen) {
            ISOException.throwIt(ISO7816.SW_RECORD_NOT_FOUND);
        }
        short n = (short) (a.photoLen - off);
        if (n > PHOTO_CHUNK) {
            n = PHOTO_CHUNK;
        }
        chunkIv(a, index);
        a.aesCbc.init(a.dek, Cipher.MODE_DECRYPT, a.scratch, S_KEY, (short) 16);
        a.aesCbc.doFinal(a.photoCt, off, n, buf, (short) 0);
        apdu.setOutgoingAndSend((short) 0, n);
    }

    /**
     * P1P2 = chunk index (must be sequential; index 0 starts a new photo). Data: 16..224 bytes, multiple of 16
     * (host pads the last chunk).
     */
    static void writePhoto(BusCardApplet a, APDU apdu) {
        a.requirePin();
        byte[] buf = apdu.getBuffer();
        short index = Util.getShort(buf, ISO7816.OFFSET_P1);
        short len = BusCardApplet.receive(apdu);
        if (len == 0 || len > PHOTO_CHUNK || (short) (len & 0x0F) != 0) {
            ISOException.throwIt(ISO7816.SW_WRONG_LENGTH);
        }
        if (index < 0 || index >= PHOTO_CHUNKS) {
            ISOException.throwIt(ISO7816.SW_INCORRECT_P1P2);
        }
        short off = (short) (index * PHOTO_CHUNK);
        if (index == 0) {
            a.rng.generateData(a.photoIv, (short) 0, (short) 16);
            a.photoLen = 0;
        } else if (off != a.photoLen) {
            ISOException.throwIt(ISO7816.SW_INCORRECT_P1P2);
        }
        chunkIv(a, index);
        a.aesCbc.init(a.dek, Cipher.MODE_ENCRYPT, a.scratch, S_KEY, (short) 16);
        a.aesCbc.doFinal(buf, ISO7816.OFFSET_CDATA, len, a.scratch, S_DATA);
        JCSystem.beginTransaction();
        Util.arrayCopy(a.scratch, S_DATA, a.photoCt, off, len);
        a.photoLen = (short) (off + len);
        JCSystem.commitTransaction();
    }

    /** Per-chunk IV = photoIv with the last two bytes XOR chunk index, written to scratch[S_KEY]. */
    private static void chunkIv(BusCardApplet a, short index) {
        byte[] scratch = a.scratch;
        Util.arrayCopyNonAtomic(a.photoIv, (short) 0, scratch, S_KEY, (short) 16);
        scratch[(short) (S_KEY + 14)] ^= (byte) (index >> 8);
        scratch[(short) (S_KEY + 15)] ^= (byte) index;
    }

    private static short padTo16(short len) {
        return (short) ((short) (len + 15) & (short) 0xFFF0);
    }
}
