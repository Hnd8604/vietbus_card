package com.buscard.applet;

import javacard.framework.APDU;
import javacard.framework.ISO7816;
import javacard.framework.ISOException;
import javacard.framework.JCSystem;
import javacard.framework.Util;
import javacard.security.Signature;

/**
 * Ví và vé tháng: TOP_UP, BUY_PASS, GET_LAST_TX, cùng bản ghi giao dịch có chữ ký thẻ mà mọi
 * lệnh làm thay đổi số dư (ở đây và trong {@link TripCommands}) ghi và trả về.
 */
final class WalletCommands implements AppletConstants {

    private WalletCommands() {
    }

    /** Cần PIN + chữ ký bên phát hành. Payload: amount(4) dateTime(6). Phản hồi: bản ghi có chữ ký. */
    static void topUp(BusCardApplet a, APDU apdu) {
        a.requireActive();
        a.requirePin();
        short topUpLen = (short) (AMOUNT_LEN + DATETIME_LEN);
        if (IssuerAuth.receiveIssuerCommand(a, apdu, INS_TOP_UP, topUpLen) != topUpLen) {
            ISOException.throwIt(ISO7816.SW_WRONG_LENGTH);
        }
        byte[] buf = apdu.getBuffer();
        byte[] scratch = a.scratch;
        short amountOff = ISO7816.OFFSET_CDATA;
        short dtOff = (short) (amountOff + AMOUNT_LEN);
        a.checkNotExpired(buf, dtOff);
        if (Util32.isZero(buf, amountOff)) {
            ISOException.throwIt(ISO7816.SW_WRONG_DATA);
        }
        // số dư mới -> scratch[S_AMOUNT2]
        if (Util32.add(a.balance, (short) 0, buf, amountOff, scratch, S_AMOUNT2)
                || Util32.compare(scratch, S_AMOUNT2, a.maxBalance, (short) 0) > 0) {
            ISOException.throwIt(SW_BALANCE_LIMIT);
        }
        JCSystem.beginTransaction();
        Util.arrayCopy(scratch, S_AMOUNT2, a.balance, (short) 0, AMOUNT_LEN);
        recordTx(a, TX_TOP_UP, buf, amountOff, null, (short) 0, null, (short) 0, buf, dtOff, (byte) 0);
        JCSystem.commitTransaction();
        sendLastRecord(a, apdu);
    }

    /**
     * Cần PIN + chữ ký bên phát hành (giống TOP_UP). Payload: passType(1) route(2) newExpiry(4) price(4)
     * dateTime(6) = 17 byte, theo sau là chữ ký bên phát hành 128 byte. Backend kiểm tra giá và hạn dùng
     * trước khi ký; thẻ trừ tiền nguyên tử.
     */
    static void buyPass(BusCardApplet a, APDU apdu) {
        a.requireActive();
        a.requirePin();
        if (IssuerAuth.receiveIssuerCommand(a, apdu, INS_BUY_PASS, BUY_PASS_LEN) != BUY_PASS_LEN) {
            ISOException.throwIt(ISO7816.SW_WRONG_LENGTH);
        }
        byte[] buf = apdu.getBuffer();
        short typeOff = ISO7816.OFFSET_CDATA;
        short routeOff = (short) (typeOff + 1);
        short expOff = (short) (routeOff + 2);
        short priceOff = (short) (expOff + DATE_LEN);
        short dtOff = (short) (priceOff + AMOUNT_LEN);
        byte type = buf[typeOff];
        if (type != PASS_SINGLE_ROUTE && type != PASS_INTERLINE) {
            ISOException.throwIt(ISO7816.SW_WRONG_DATA);
        }
        a.checkNotExpired(buf, dtOff);
        if (Util32.compare(buf, expOff, buf, dtOff) <= 0) { // hạn mới phải sau hôm nay
            ISOException.throwIt(ISO7816.SW_WRONG_DATA);
        }
        if (Util32.compare(a.balance, (short) 0, buf, priceOff) < 0) {
            ISOException.throwIt(SW_INSUFFICIENT_FUNDS);
        }
        JCSystem.beginTransaction();
        Util32.sub(a.balance, (short) 0, buf, priceOff, a.balance, (short) 0);
        a.passType = type;
        Util.arrayCopy(buf, routeOff, a.passRoute, (short) 0, (short) 2);
        Util.arrayCopy(buf, expOff, a.passExpiry, (short) 0, DATE_LEN);
        recordTx(a, TX_BUY_PASS, buf, priceOff, buf, routeOff, null, (short) 0, buf, dtOff, type);
        JCSystem.commitTransaction();
        sendLastRecord(a, apdu);
    }

    /** Gửi lại bản ghi có chữ ký gần nhất; 6A88 nếu thẻ chưa thực hiện giao dịch nào. */
    static void getLastTx(BusCardApplet a, APDU apdu) {
        a.requireState(ST_PERSONALIZED, true);
        if (Util32.isZero(a.txCounter, (short) 0)) {
            ISOException.throwIt(SW_NO_RECORD);
        }
        sendLastRecord(a, apdu);
    }

    /** Phải gọi bên trong một transaction: tăng bộ đếm và ghi {@code lastRecord}. */
    static void recordTx(BusCardApplet a, byte type, byte[] amt, short amtOff, byte[] route, short routeOff,
                         byte[] station, short stationOff, byte[] dt, short dtOff, byte txFlags) {
        byte[] rec = a.lastRecord;
        Util32.increment(a.txCounter, (short) 0);
        Util.arrayCopy(a.cardId, (short) 0, rec, (short) 0, CARD_ID_LEN);
        Util.arrayCopy(a.txCounter, (short) 0, rec, REC_COUNTER, (short) 4);
        rec[REC_TYPE] = type;
        Util.arrayCopy(amt, amtOff, rec, REC_AMOUNT, AMOUNT_LEN);
        Util.arrayCopy(a.balance, (short) 0, rec, REC_BALANCE, AMOUNT_LEN);
        // Gán từng byte thay cho Util.arrayFillNonAtomic: hàm đó không tham gia giao dịch, mất điện trước commit sẽ
        // để lại tuyến/trạm bằng 0 trong bản ghi cũ đã được khôi phục.
        if (route != null) {
            Util.arrayCopy(route, routeOff, rec, REC_ROUTE, (short) 2);
        } else {
            rec[REC_ROUTE] = 0;
            rec[(short) (REC_ROUTE + 1)] = 0;
        }
        if (station != null) {
            Util.arrayCopy(station, stationOff, rec, REC_STATION, (short) 2);
        } else {
            rec[REC_STATION] = 0;
            rec[(short) (REC_STATION + 1)] = 0;
        }
        Util.arrayCopy(dt, dtOff, rec, REC_TIME, DATETIME_LEN);
        rec[REC_FLAGS] = txFlags;
    }

    /** Phản hồi: record(40) || chữ ký RSA-SHA256(128). */
    static void sendLastRecord(BusCardApplet a, APDU apdu) {
        byte[] buf = apdu.getBuffer();
        Util.arrayCopyNonAtomic(a.lastRecord, (short) 0, buf, (short) 0, REC_LEN);
        a.cardSigner.init(a.cardKeyPair.getPrivate(), Signature.MODE_SIGN);
        short sigLen = a.cardSigner.sign(a.lastRecord, (short) 0, REC_LEN, buf, REC_LEN);
        apdu.setOutgoingAndSend((short) 0, (short) (REC_LEN + sigLen));
    }
}
