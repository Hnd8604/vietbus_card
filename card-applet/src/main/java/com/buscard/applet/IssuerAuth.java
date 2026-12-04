package com.buscard.applet;

import javacard.framework.APDU;
import javacard.framework.ISO7816;
import javacard.framework.ISOException;
import javacard.framework.Util;
import javacard.security.Signature;

/**
 * Cho phép của bên phát hành: GET_CHALLENGE cấp một chuỗi thử thách dùng một lần của thẻ, và mọi lệnh cần bên phát hành cho phép
 * phải mang chữ ký RSA của bên phát hành trên challenge(16) || cardId(16) || INS(1) || payload.
 */
final class IssuerAuth implements AppletConstants {

    private IssuerAuth() {
    }

    /** Chuỗi thử thách 16 byte mới cho một lệnh cần bên phát hành cho phép trong phiên này. */
    static void getChallenge(BusCardApplet a, APDU apdu) {
        byte[] buf = apdu.getBuffer();
        a.rng.generateData(a.challenge, (short) 0, CHALLENGE_LEN);
        a.flags[0] = true;
        Util.arrayCopyNonAtomic(a.challenge, (short) 0, buf, (short) 0, CHALLENGE_LEN);
        apdu.setOutgoingAndSend((short) 0, CHALLENGE_LEN);
    }

    /** Nhận một lệnh có chữ ký bên phát hành và trả về độ dài payload (dữ liệu trừ chữ ký). */
    static short receiveIssuerCommand(BusCardApplet a, APDU apdu, byte ins) {
        return receiveIssuerCommand(a, apdu, ins, (short) -1);
    }

    /**
     * Như trên; dữ liệu dài đúng {@code bareLen} byte là payload gửi không kèm chữ ký, bị từ chối với
     * 6A96 (và chuỗi thử thách bị tiêu thụ) thay vì báo lỗi độ dài.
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
     * Xác minh chữ ký bên phát hành trên challenge(16) || cardId(16) || INS(1) || payload.
     * Chữ ký (128 byte) nằm sau payload trong dữ liệu lệnh. Tiêu thụ chuỗi thử thách.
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
