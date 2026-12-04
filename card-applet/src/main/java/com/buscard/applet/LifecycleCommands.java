package com.buscard.applet;

import javacard.framework.APDU;
import javacard.framework.ISO7816;
import javacard.framework.ISOException;
import javacard.framework.JCSystem;
import javacard.framework.Util;

/** Vòng đời thẻ: PERSONALIZE, ACTIVATE, SET_STATUS (khóa, mở khóa, thu hồi) và UPDATE_PARAMS. */
final class LifecycleCommands implements AppletConstants {

    private LifecycleCommands() {
    }

    /**
     * Dữ liệu: cardId(16) cardExpiry(4) category(1) issuerModulus(128) issuerExpLen(1) issuerExp pinLen(1) pin.
     * Sinh cặp khóa của thẻ ngay trên thẻ. Phản hồi: khóa công khai của thẻ.
     */
    static void personalize(BusCardApplet a, APDU apdu) {
        if (a.state != ST_INSTALLED) {
            ISOException.throwIt(ISO7816.SW_CONDITIONS_NOT_SATISFIED);
        }
        byte[] buf = apdu.getBuffer();
        short len = BusCardApplet.receive(apdu);
        short o = ISO7816.OFFSET_CDATA;
        short end = (short) (o + len);
        if (len < (short) (CARD_ID_LEN + DATE_LEN + 1 + RSA_LEN + 1)) {
            ISOException.throwIt(ISO7816.SW_WRONG_LENGTH);
        }
        // Kiểm tra toàn bộ lệnh trước khi ghi bất cứ thứ gì, để lần từ chối không làm thay đổi thẻ.
        short idOff = o;
        short expiryOff = (short) (idOff + CARD_ID_LEN);
        short categoryOff = (short) (expiryOff + DATE_LEN);
        short modOff = (short) (categoryOff + 1);
        short expLenOff = (short) (modOff + RSA_LEN);
        checkCategory(buf[categoryOff]);
        short expLen = (short) (buf[expLenOff] & 0xFF);
        short expOff = (short) (expLenOff + 1);
        if (expLen == 0 || expLen > 4 || (short) (expOff + expLen + 1) > end) {
            ISOException.throwIt(ISO7816.SW_WRONG_DATA);
        }
        short pinLenOff = (short) (expOff + expLen);
        short pinLen = (short) (buf[pinLenOff] & 0xFF);
        o = (short) (pinLenOff + 1);
        if ((short) (o + pinLen) != end) {
            ISOException.throwIt(ISO7816.SW_WRONG_LENGTH);
        }
        PinCommands.checkPinLength(pinLen);

        Util.arrayCopy(buf, idOff, a.cardId, (short) 0, CARD_ID_LEN);
        Util.arrayCopy(buf, expiryOff, a.cardExpiry, (short) 0, DATE_LEN);
        a.category = buf[categoryOff];
        a.issuerKey.setModulus(buf, modOff, RSA_LEN);
        a.issuerKey.setExponent(buf, expOff, expLen);
        PinCommands.resetPinAndDataKey(a, buf, o, pinLen);

        a.cardKeyPair.genKeyPair();
        Util.arrayFillNonAtomic(a.balance, (short) 0, AMOUNT_LEN, (byte) 0);
        Util.arrayFillNonAtomic(a.txCounter, (short) 0, (short) 4, (byte) 0);
        a.state = ST_PERSONALIZED;
        apdu.setOutgoingAndSend((short) 0, IdentityCommands.writeCardPublicKey(a, buf));
    }

    /** Có chữ ký bên phát hành, payload rỗng. PERSONALIZED -> ACTIVE. */
    static void activate(BusCardApplet a, APDU apdu) {
        if (a.state != ST_PERSONALIZED) {
            ISOException.throwIt(ISO7816.SW_CONDITIONS_NOT_SATISFIED);
        }
        if (IssuerAuth.receiveIssuerCommand(a, apdu, INS_ACTIVATE) != 0) {
            ISOException.throwIt(ISO7816.SW_WRONG_LENGTH);
        }
        a.state = ST_ACTIVE;
    }

    /** Có chữ ký bên phát hành. Payload: newState(1) = ACTIVE | LOCKED | REVOKED. */
    static void setStatus(BusCardApplet a, APDU apdu) {
        if (a.state != ST_ACTIVE && a.state != ST_LOCKED) {
            ISOException.throwIt(ISO7816.SW_CONDITIONS_NOT_SATISFIED);
        }
        if (IssuerAuth.receiveIssuerCommand(a, apdu, INS_SET_STATUS) != 1) {
            ISOException.throwIt(ISO7816.SW_WRONG_LENGTH);
        }
        byte target = apdu.getBuffer()[ISO7816.OFFSET_CDATA];
        if (target != ST_LOCKED && target != ST_REVOKED && target != ST_ACTIVE) {
            ISOException.throwIt(ISO7816.SW_WRONG_DATA);
        }
        if (target == ST_ACTIVE && a.state == ST_LOCKED
                && (a.lockReason == LOCK_PIN || a.pin.getTriesRemaining() == 0)) {
            // PIN bị khóa chỉ được gỡ bằng UNBLOCK_PIN (PIN mới), không bao giờ bằng mở khóa thường, kể cả khi admin
            // đã khóa chồng lên.
            ISOException.throwIt(ISO7816.SW_CONDITIONS_NOT_SATISFIED);
        }
        JCSystem.beginTransaction();
        if (target == ST_LOCKED) {
            if (a.state != ST_LOCKED) {
                a.stateBeforeLock = a.state;
            }
            a.state = ST_LOCKED;
            a.lockReason = LOCK_ADMIN;
        } else if (target == ST_REVOKED) {
            a.state = ST_REVOKED;
        } else if (a.state == ST_LOCKED) {
            a.state = a.restoredState();
            a.lockReason = LOCK_NONE;
        }
        JCSystem.commitTransaction();
    }

    /** Có chữ ký bên phát hành. Payload: category(1) cardExpiry(4). */
    static void updateParams(BusCardApplet a, APDU apdu) {
        a.requireState(ST_PERSONALIZED, true);
        if (IssuerAuth.receiveIssuerCommand(a, apdu, INS_UPDATE_PARAMS) != (short) (1 + DATE_LEN)) {
            ISOException.throwIt(ISO7816.SW_WRONG_LENGTH);
        }
        byte[] buf = apdu.getBuffer();
        checkCategory(buf[ISO7816.OFFSET_CDATA]);
        JCSystem.beginTransaction();
        a.category = buf[ISO7816.OFFSET_CDATA];
        Util.arrayCopy(buf, (short) (ISO7816.OFFSET_CDATA + 1), a.cardExpiry, (short) 0, DATE_LEN);
        JCSystem.commitTransaction();
    }

    private static void checkCategory(byte c) {
        if (c < 0 || c > CATEGORY_MAX) {
            ISOException.throwIt(ISO7816.SW_WRONG_DATA);
        }
    }
}
