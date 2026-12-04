package com.buscard.applet;

import javacard.framework.APDU;
import javacard.framework.ISO7816;
import javacard.framework.ISOException;
import javacard.framework.Util;
import javacard.security.RSAPublicKey;
import javacard.security.Signature;

/** Public card information and card authentication: GET_INFO, GET_PUBLIC_KEY, INTERNAL_AUTH. */
final class IdentityCommands implements AppletConstants {

    private IdentityCommands() {
    }

    /**
     * state(1) lockReason(1) cardId(16) cardExpiry(4) category(1) balance(4) passType(1) passRoute(2)
     * passExpiry(4) onBoard(1) tripRoute(2) tripStation(2) tripTime(6) txCounter(4) pinTries(1) photoLen(2)
     * = 52 bytes.
     */
    static void getInfo(BusCardApplet a, APDU apdu) {
        byte[] buf = apdu.getBuffer();
        short o = 0;
        buf[o++] = a.state;
        buf[o++] = a.lockReason;
        o = Util.arrayCopyNonAtomic(a.cardId, (short) 0, buf, o, CARD_ID_LEN);
        o = Util.arrayCopyNonAtomic(a.cardExpiry, (short) 0, buf, o, DATE_LEN);
        buf[o++] = a.category;
        o = Util.arrayCopyNonAtomic(a.balance, (short) 0, buf, o, AMOUNT_LEN);
        buf[o++] = a.passType;
        o = Util.arrayCopyNonAtomic(a.passRoute, (short) 0, buf, o, (short) 2);
        o = Util.arrayCopyNonAtomic(a.passExpiry, (short) 0, buf, o, DATE_LEN);
        buf[o++] = a.onBoard;
        o = Util.arrayCopyNonAtomic(a.tripRoute, (short) 0, buf, o, (short) 2);
        o = Util.arrayCopyNonAtomic(a.tripStation, (short) 0, buf, o, (short) 2);
        o = Util.arrayCopyNonAtomic(a.tripTime, (short) 0, buf, o, DATETIME_LEN);
        o = Util.arrayCopyNonAtomic(a.txCounter, (short) 0, buf, o, (short) 4);
        buf[o++] = a.pin.getTriesRemaining();
        o = Util.setShort(buf, o, a.photoLen);
        apdu.setOutgoingAndSend((short) 0, o);
    }

    /** modLen(2) modulus expLen(2) exponent. */
    static void getPublicKey(BusCardApplet a, APDU apdu) {
        a.requireState(ST_PERSONALIZED, true);
        apdu.setOutgoingAndSend((short) 0, writeCardPublicKey(a, apdu.getBuffer()));
    }

    /**
     * Data: reader challenge (8..32 bytes). P1 = 00: RSA-SHA256 signature over challenge || cardId || txCounter.
     * P1 = 01 (PIN attestation): only when the PIN was verified in this session, signature over
     * challenge || cardId || txCounter || 01. Other P1 values: 6A86.
     */
    static void internalAuth(BusCardApplet a, APDU apdu) {
        a.requireState(ST_PERSONALIZED, true);
        byte[] buf = apdu.getBuffer();
        byte mode = buf[ISO7816.OFFSET_P1];
        if (mode != AUTH_PLAIN && mode != AUTH_PIN) {
            ISOException.throwIt(ISO7816.SW_INCORRECT_P1P2);
        }
        if (mode == AUTH_PIN && (!a.pin.isValidated() || !a.flags[1])) {
            ISOException.throwIt(ISO7816.SW_SECURITY_STATUS_NOT_SATISFIED);
        }
        short len = BusCardApplet.receive(apdu);
        if (len < 8 || len > 32) {
            ISOException.throwIt(ISO7816.SW_WRONG_LENGTH);
        }
        byte[] scratch = a.scratch;
        // Move the challenge out of the way: the signature is written at offset 0.
        Util.arrayCopyNonAtomic(buf, ISO7816.OFFSET_CDATA, scratch, S_DATA, len);
        Util.arrayCopyNonAtomic(a.txCounter, (short) 0, scratch, S_AMOUNT, (short) 4);
        scratch[(short) (S_AMOUNT + 4)] = AUTH_PIN;
        a.cardSigner.init(a.cardKeyPair.getPrivate(), Signature.MODE_SIGN);
        a.cardSigner.update(scratch, S_DATA, len);
        a.cardSigner.update(a.cardId, (short) 0, CARD_ID_LEN);
        short sigLen = a.cardSigner.sign(scratch, S_AMOUNT, mode == AUTH_PIN ? (short) 5 : (short) 4, buf, (short) 0);
        apdu.setOutgoingAndSend((short) 0, sigLen);
    }

    /** Writes modLen(2) modulus expLen(2) exponent at offset 0 and returns the length. */
    static short writeCardPublicKey(BusCardApplet a, byte[] buf) {
        RSAPublicKey pub = (RSAPublicKey) a.cardKeyPair.getPublic();
        short modLen = pub.getModulus(buf, (short) 2);
        Util.setShort(buf, (short) 0, modLen);
        short expLenOff = (short) (2 + modLen);
        short expLen = pub.getExponent(buf, (short) (expLenOff + 2));
        Util.setShort(buf, expLenOff, expLen);
        return (short) (expLenOff + 2 + expLen);
    }
}
