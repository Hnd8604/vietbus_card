package com.buscard.applet;

import javacard.framework.APDU;
import javacard.framework.ISO7816;
import javacard.framework.ISOException;
import javacard.framework.JCSystem;
import javacard.framework.Util;
import javacard.security.Signature;

/**
 * Wallet and monthly pass: TOP_UP, BUY_PASS, GET_LAST_TX, plus the card-signed transaction record that every
 * balance-changing command (here and in {@link TripCommands}) writes and returns.
 */
final class WalletCommands implements AppletConstants {

    private WalletCommands() {
    }

    /** Requires PIN + issuer signature. Payload: amount(4) dateTime(6). Response: signed record. */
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
        // new balance -> scratch[S_AMOUNT2]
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
     * Requires PIN + issuer signature (like TOP_UP). Payload: passType(1) route(2) newExpiry(4) price(4)
     * dateTime(6) = 17 bytes, followed by the 128-byte issuer signature. The backend checks price and expiry
     * before signing; the card debits atomically.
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
        if (Util32.compare(buf, expOff, buf, dtOff) <= 0) { // new expiry must be after today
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

    /** Re-sends the last signed record; 6A88 if the card has not made any transaction yet. */
    static void getLastTx(BusCardApplet a, APDU apdu) {
        a.requireState(ST_PERSONALIZED, true);
        if (Util32.isZero(a.txCounter, (short) 0)) {
            ISOException.throwIt(SW_NO_RECORD);
        }
        sendLastRecord(a, apdu);
    }

    /** Must be called inside a transaction: increments the counter and writes {@code lastRecord}. */
    static void recordTx(BusCardApplet a, byte type, byte[] amt, short amtOff, byte[] route, short routeOff,
                         byte[] station, short stationOff, byte[] dt, short dtOff, byte txFlags) {
        byte[] rec = a.lastRecord;
        Util32.increment(a.txCounter, (short) 0);
        Util.arrayCopy(a.cardId, (short) 0, rec, (short) 0, CARD_ID_LEN);
        Util.arrayCopy(a.txCounter, (short) 0, rec, REC_COUNTER, (short) 4);
        rec[REC_TYPE] = type;
        Util.arrayCopy(amt, amtOff, rec, REC_AMOUNT, AMOUNT_LEN);
        Util.arrayCopy(a.balance, (short) 0, rec, REC_BALANCE, AMOUNT_LEN);
        if (route != null) {
            Util.arrayCopy(route, routeOff, rec, REC_ROUTE, (short) 2);
        } else {
            Util.arrayFillNonAtomic(rec, REC_ROUTE, (short) 2, (byte) 0);
        }
        if (station != null) {
            Util.arrayCopy(station, stationOff, rec, REC_STATION, (short) 2);
        } else {
            Util.arrayFillNonAtomic(rec, REC_STATION, (short) 2, (byte) 0);
        }
        Util.arrayCopy(dt, dtOff, rec, REC_TIME, DATETIME_LEN);
        rec[REC_FLAGS] = txFlags;
    }

    /** Response: record(40) || RSA-SHA256 signature(128). */
    static void sendLastRecord(BusCardApplet a, APDU apdu) {
        byte[] buf = apdu.getBuffer();
        Util.arrayCopyNonAtomic(a.lastRecord, (short) 0, buf, (short) 0, REC_LEN);
        a.cardSigner.init(a.cardKeyPair.getPrivate(), Signature.MODE_SIGN);
        short sigLen = a.cardSigner.sign(a.lastRecord, (short) 0, REC_LEN, buf, REC_LEN);
        apdu.setOutgoingAndSend((short) 0, (short) (REC_LEN + sigLen));
    }
}
