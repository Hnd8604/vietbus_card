package com.buscard.applet;

import javacard.framework.APDU;
import javacard.framework.ISO7816;
import javacard.framework.ISOException;
import javacard.framework.JCSystem;
import javacard.framework.Util;
import javacardx.crypto.Cipher;

/**
 * PIN và khóa dữ liệu: VERIFY_PIN, CHANGE_PIN, UNBLOCK_PIN. Khóa dữ liệu hồ sơ/ảnh (DEK) là ngẫu nhiên và được lưu
 * ở dạng bọc bởi KEK = SHA-256(PIN || salt)[0..16]; PIN đúng sẽ mở bọc nó cho phiên.
 */
final class PinCommands implements AppletConstants {

    private PinCommands() {
    }

    static void verifyPin(BusCardApplet a, APDU apdu) {
        if (a.state == ST_LOCKED) {
            ISOException.throwIt(a.lockReason == LOCK_PIN ? SW_PIN_BLOCKED : SW_CARD_BLOCKED);
        }
        if (a.state == ST_REVOKED) {
            ISOException.throwIt(SW_CARD_BLOCKED);
        }
        if (a.state != ST_PERSONALIZED && a.state != ST_ACTIVE) {
            ISOException.throwIt(ISO7816.SW_CONDITIONS_NOT_SATISFIED);
        }
        byte[] buf = apdu.getBuffer();
        short len = BusCardApplet.receive(apdu);
        if (a.pin.getTriesRemaining() == 0) {
            ISOException.throwIt(SW_PIN_BLOCKED);
        }
        if (len < PIN_MIN || len > PIN_MAX || !a.pin.check(buf, ISO7816.OFFSET_CDATA, (byte) len)) {
            byte left = a.pin.getTriesRemaining();
            if (left == 0) {
                JCSystem.beginTransaction();
                a.stateBeforeLock = a.state;
                a.state = ST_LOCKED;
                a.lockReason = LOCK_PIN;
                JCSystem.commitTransaction();
                ISOException.throwIt(SW_PIN_BLOCKED);
            }
            ISOException.throwIt((short) (SW_PIN_TRIES_BASE | left));
        }
        // PIN đúng: mở bọc DEK bằng KEK suy ra từ PIN.
        deriveKek(a, buf, ISO7816.OFFSET_CDATA, len);
        a.aesEcb.init(a.kek, Cipher.MODE_DECRYPT);
        a.aesEcb.doFinal(a.wrappedDek, (short) 0, (short) 16, a.scratch, S_KEY);
        a.dek.setKey(a.scratch, S_KEY);
        Util.arrayFillNonAtomic(a.scratch, S_DIGEST, S_AMOUNT, (byte) 0);
        a.flags[1] = true;
    }

    /** Cần PIN. Dữ liệu: newPin. Bọc lại DEK hiện có bằng PIN mới; hồ sơ vẫn đọc được. */
    static void changePin(BusCardApplet a, APDU apdu) {
        a.requirePin();
        byte[] buf = apdu.getBuffer();
        short len = BusCardApplet.receive(apdu);
        checkPinLength(len);
        a.dek.getKey(a.scratch, S_KEY);
        JCSystem.beginTransaction();
        a.pin.update(buf, ISO7816.OFFSET_CDATA, (byte) len);
        a.rng.generateData(a.pinSalt, (short) 0, (short) 16);
        wrapDek(a, buf, ISO7816.OFFSET_CDATA, len);
        JCSystem.commitTransaction();
        Util.arrayFillNonAtomic(a.scratch, S_DIGEST, S_AMOUNT, (byte) 0);
        // pin.update() xóa cờ đã xác thực; giữ phiên ở trạng thái mở cho chủ thẻ.
        a.pin.check(buf, ISO7816.OFFSET_CDATA, (byte) len);
    }

    /**
     * Có chữ ký bên phát hành. Payload: pinLen(1) pin. Đặt PIN mới và DEK mới; hồ sơ/ảnh mã hóa cũ
     * không thể khôi phục nếu không có PIN cũ, nên chúng bị xóa và phải ghi lại từ backend.
     */
    static void unblockPin(BusCardApplet a, APDU apdu) {
        a.requireState(ST_PERSONALIZED, true);
        short payloadLen = IssuerAuth.receiveIssuerCommand(a, apdu, INS_UNBLOCK_PIN);
        byte[] buf = apdu.getBuffer();
        short pinLen = (short) (buf[ISO7816.OFFSET_CDATA] & 0xFF);
        if (payloadLen != (short) (pinLen + 1)) {
            ISOException.throwIt(ISO7816.SW_WRONG_LENGTH);
        }
        checkPinLength(pinLen);
        JCSystem.beginTransaction();
        resetPinAndDataKey(a, buf, (short) (ISO7816.OFFSET_CDATA + 1), pinLen);
        if (a.state == ST_LOCKED && a.lockReason == LOCK_PIN) {
            // Quay về trạng thái của thẻ trước khi khóa PIN: thẻ không bao giờ đến ACTIVE mà không qua ACTIVATE.
            a.state = a.restoredState();
            a.lockReason = LOCK_NONE;
        }
        JCSystem.commitTransaction();
    }

    /** PIN mới, salt mới, DEK ngẫu nhiên mới; xóa dữ liệu đã mã hóa. */
    static void resetPinAndDataKey(BusCardApplet a, byte[] pinBuf, short pinOff, short pinLen) {
        checkPinLength(pinLen);
        a.pin.update(pinBuf, pinOff, (byte) pinLen);
        a.rng.generateData(a.pinSalt, (short) 0, (short) 16);
        a.rng.generateData(a.scratch, S_KEY, (short) 16);
        wrapDek(a, pinBuf, pinOff, pinLen);
        Util.arrayFillNonAtomic(a.scratch, S_DIGEST, S_AMOUNT, (byte) 0);
        a.profileLen = 0;
        a.photoLen = 0;
        a.flags[1] = false;
    }

    static void checkPinLength(short len) {
        if (len < PIN_MIN || len > PIN_MAX) {
            ISOException.throwIt(ISO7816.SW_WRONG_DATA);
        }
    }

    /** wrappedDek = AES-ECB(KEK(pin, salt), scratch[S_KEY..+16]). */
    private static void wrapDek(BusCardApplet a, byte[] pinBuf, short pinOff, short pinLen) {
        deriveKek(a, pinBuf, pinOff, pinLen);
        a.aesEcb.init(a.kek, Cipher.MODE_ENCRYPT);
        a.aesEcb.doFinal(a.scratch, S_KEY, (short) 16, a.scratch, S_DIGEST);
        Util.arrayCopy(a.scratch, S_DIGEST, a.wrappedDek, (short) 0, (short) 16);
    }

    /** KEK = SHA-256(pin || salt)[0..16]. */
    private static void deriveKek(BusCardApplet a, byte[] pinBuf, short pinOff, short pinLen) {
        a.sha256.reset();
        a.sha256.update(pinBuf, pinOff, pinLen);
        a.sha256.doFinal(a.pinSalt, (short) 0, (short) 16, a.scratch, S_DIGEST);
        a.kek.setKey(a.scratch, S_DIGEST);
    }
}
