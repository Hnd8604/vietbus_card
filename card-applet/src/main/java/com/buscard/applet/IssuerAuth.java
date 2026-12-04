package com.buscard.applet;

import javacard.framework.APDU;
import javacard.framework.ISO7816;
import javacard.framework.ISOException;
import javacard.framework.Util;
import javacard.security.Signature;

/**
 * Issuer authorization: GET_CHALLENGE hands out a one-shot card challenge, and every issuer-authorized command
 * must carry the issuer's RSA signature over challenge(16) || cardId(16) || INS(1) || payload.
 */
final class IssuerAuth implements AppletConstants {

    private IssuerAuth() {
    }

    /** Fresh 16-byte challenge for one issuer-authorized command in this session. */
    static void getChallenge(BusCardApplet a, APDU apdu) {
        byte[] buf = apdu.getBuffer();
        a.rng.generateData(a.challenge, (short) 0, CHALLENGE_LEN);
        a.flags[0] = true;
        Util.arrayCopyNonAtomic(a.challenge, (short) 0, buf, (short) 0, CHALLENGE_LEN);
        apdu.setOutgoingAndSend((short) 0, CHALLENGE_LEN);
    }

    /** Receives an issuer-signed command and returns the payload length (data minus signature). */
    static short receiveIssuerCommand(BusCardApplet a, APDU apdu, byte ins) {
        return receiveIssuerCommand(a, apdu, ins, (short) -1);
    }

    /**
     * As above; data of exactly {@code bareLen} bytes is the payload sent without its signature, refused with
     * 6A96 (and the challenge is consumed) rather than as a length error.
     */
    static short receiveIssuerCommand(BusCardApplet a, APDU apdu, byte ins, short bareLen) {
        short len = BusCardApplet.receive(apdu);
        if (len == bareLen) {
            consumeChallenge(a);
            ISOException.throwIt(SW_ISSUER_AUTH_FAILED);
        }
        if (len < RSA_LEN) {
            ISOException.throwIt(ISO7816.SW_WRONG_LENGTH);
        }
        short payloadLen = (short) (len - RSA_LEN);
        verifyIssuer(a, ins, apdu.getBuffer(), ISO7816.OFFSET_CDATA, payloadLen);
        return payloadLen;
    }

    /**
     * Verifies issuer signature over challenge(16) || cardId(16) || INS(1) || payload.
     * The signature (128 bytes) follows the payload in the command data. Consumes the challenge.
     */
    private static void verifyIssuer(BusCardApplet a, byte ins, byte[] buf, short payloadOff, short payloadLen) {
        if (!a.flags[0]) {
            ISOException.throwIt(ISO7816.SW_CONDITIONS_NOT_SATISFIED);
        }
        a.flags[0] = false;
        Signature v = a.issuerVerifier;
        v.init(a.issuerKey, Signature.MODE_VERIFY);
        v.update(a.challenge, (short) 0, CHALLENGE_LEN);
        v.update(a.cardId, (short) 0, CARD_ID_LEN);
        a.scratch[S_DATA] = ins;
        v.update(a.scratch, S_DATA, (short) 1);
        boolean ok = v.verify(buf, payloadOff, payloadLen, buf, (short) (payloadOff + payloadLen), RSA_LEN);
        Util.arrayFillNonAtomic(a.challenge, (short) 0, CHALLENGE_LEN, (byte) 0);
        if (!ok) {
            ISOException.throwIt(SW_ISSUER_AUTH_FAILED);
        }
    }

    private static void consumeChallenge(BusCardApplet a) {
        a.flags[0] = false;
        Util.arrayFillNonAtomic(a.challenge, (short) 0, CHALLENGE_LEN, (byte) 0);
    }
}
