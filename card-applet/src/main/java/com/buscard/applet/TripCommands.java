package com.buscard.applet;

import javacard.framework.APDU;
import javacard.framework.ISO7816;
import javacard.framework.ISOException;
import javacard.framework.JCSystem;
import javacard.framework.Util;

/**
 * Lên và xuống xe: TAP_IN và TAP_OUT. Không cần PIN, để nhanh. Tuyến FLAT trừ tiền khi quẹt lên, tuyến DISTANCE khi
 * quẹt xuống; vé tháng còn hạn trên tuyến khiến chuyến đi miễn phí; quên quẹt xuống bị tính tiền phạt.
 */
final class TripCommands implements AppletConstants {

    private TripCommands() {
    }

    /**
     * Dữ liệu: route(2) station(2) dateTime(6) fare(4) penalty(4) routeMode(1) = 19 byte.
     * <ul>
     *   <li>Tuyến FLAT: trừ {@code fare} ngay (trừ khi được vé tháng bao phủ).</li>
     *   <li>Tuyến DISTANCE: không trừ gì lúc này; {@code fare} là số dư tối thiểu để được lên xe.</li>
     *   <li>Nếu chuyến theo chặng trước chưa từng đóng, trừ {@code penalty} (giá tối đa của tuyến đó).</li>
     * </ul>
     */
    static void tapIn(BusCardApplet a, APDU apdu) {
        a.requireActive();
        byte[] buf = apdu.getBuffer();
        if (BusCardApplet.receive(apdu) != 19) {
            ISOException.throwIt(ISO7816.SW_WRONG_LENGTH);
        }
        byte[] scratch = a.scratch;
        short routeOff = ISO7816.OFFSET_CDATA;
        short stationOff = (short) (routeOff + 2);
        short dtOff = (short) (stationOff + 2);
        short fareOff = (short) (dtOff + DATETIME_LEN);
        short penaltyOff = (short) (fareOff + AMOUNT_LEN);
        byte mode = buf[(short) (penaltyOff + AMOUNT_LEN)];
        if (mode != ROUTE_FLAT && mode != ROUTE_DISTANCE) {
            ISOException.throwIt(ISO7816.SW_WRONG_DATA);
        }
        a.checkNotExpired(buf, dtOff);

        // FLAG_PASS_USED chỉ mô tả chuyến đi này; FLAG_PENALTY đánh dấu tiền phạt của chuyến quên quẹt.
        byte txFlags = 0;
        Util.arrayFillNonAtomic(scratch, S_AMOUNT, AMOUNT_LEN, (byte) 0); // tiền phạt, rồi số tiền trừ lúc này
        // Chuyến quên quẹt được xét theo ngày lên xe của chính nó, không theo ngày của lần quẹt này.
        if (a.onBoard != 0 && !passCovers(a, a.tripRoute, (short) 0, a.tripTime, (short) 0)) {
            Util.arrayCopyNonAtomic(buf, penaltyOff, scratch, S_AMOUNT, AMOUNT_LEN);
            txFlags |= FLAG_PENALTY;
        }
        boolean covered = passCovers(a, buf, routeOff, buf, dtOff);
        if (covered) {
            txFlags |= FLAG_PASS_USED;
        }
        // required = penalty + (fare nếu không được bao phủ); với DISTANCE giá vé chỉ dùng để kiểm tra số dư.
        Util.arrayCopyNonAtomic(scratch, S_AMOUNT, scratch, S_AMOUNT2, AMOUNT_LEN);
        boolean overflow = !covered && Util32.add(scratch, S_AMOUNT, buf, fareOff, scratch, S_AMOUNT2);
        if (overflow || Util32.compare(a.balance, (short) 0, scratch, S_AMOUNT2) < 0) {
            // Chỉ báo "sai tuyến" khi vé tháng còn hạn hôm nay nhưng không dùng được ở đây và riêng tiền phạt thì đủ trả,
            // tức là vé tháng lẽ ra đã giúp chuyến đi này thực hiện được.
            if (!covered && passValidOn(a, buf, dtOff)
                    && Util32.compare(a.balance, (short) 0, scratch, S_AMOUNT) >= 0) {
                ISOException.throwIt(SW_PASS_WRONG_ROUTE);
            }
            ISOException.throwIt(SW_INSUFFICIENT_FUNDS);
        }
        if (!covered && mode == ROUTE_FLAT) {
            Util.arrayCopyNonAtomic(scratch, S_AMOUNT2, scratch, S_AMOUNT, AMOUNT_LEN);
        }

        JCSystem.beginTransaction();
        Util32.sub(a.balance, (short) 0, scratch, S_AMOUNT, a.balance, (short) 0);
        a.onBoard = (mode == ROUTE_DISTANCE) ? (byte) 1 : (byte) 0;
        Util.arrayCopy(buf, routeOff, a.tripRoute, (short) 0, (short) 2);
        Util.arrayCopy(buf, stationOff, a.tripStation, (short) 0, (short) 2);
        Util.arrayCopy(buf, dtOff, a.tripTime, (short) 0, DATETIME_LEN);
        WalletCommands.recordTx(a, TX_TAP_IN, scratch, S_AMOUNT, buf, routeOff, buf, stationOff, buf, dtOff, txFlags);
        JCSystem.commitTransaction();
        WalletCommands.sendLastRecord(a, apdu);
    }

    /** Dữ liệu: route(2) station(2) dateTime(6) fare(4) = 14 byte. Đóng chuyến DISTANCE đang mở. */
    static void tapOut(BusCardApplet a, APDU apdu) {
        a.requireActive();
        byte[] buf = apdu.getBuffer();
        if (BusCardApplet.receive(apdu) != 14) {
            ISOException.throwIt(ISO7816.SW_WRONG_LENGTH);
        }
        byte[] scratch = a.scratch;
        short routeOff = ISO7816.OFFSET_CDATA;
        short stationOff = (short) (routeOff + 2);
        short dtOff = (short) (stationOff + 2);
        short fareOff = (short) (dtOff + DATETIME_LEN);
        if (a.onBoard == 0 || Util.arrayCompare(buf, routeOff, a.tripRoute, (short) 0, (short) 2) != 0) {
            ISOException.throwIt(SW_NOT_ON_BOARD);
        }
        byte txFlags = 0;
        // Việc bao phủ được quyết định theo ngày lên xe, như với chuyến quên quẹt: chuyến lên xe vào ngày cuối
        // của vé tháng vẫn miễn phí khi đóng sau nửa đêm.
        if (passCovers(a, a.tripRoute, (short) 0, a.tripTime, (short) 0)) {
            txFlags = FLAG_PASS_USED;
            Util.arrayFillNonAtomic(scratch, S_AMOUNT, AMOUNT_LEN, (byte) 0);
        } else {
            Util.arrayCopyNonAtomic(buf, fareOff, scratch, S_AMOUNT, AMOUNT_LEN);
        }
        if (Util32.compare(a.balance, (short) 0, scratch, S_AMOUNT) < 0) {
            ISOException.throwIt(SW_INSUFFICIENT_FUNDS);
        }
        JCSystem.beginTransaction();
        Util32.sub(a.balance, (short) 0, scratch, S_AMOUNT, a.balance, (short) 0);
        a.onBoard = 0;
        WalletCommands.recordTx(a, TX_TAP_OUT, scratch, S_AMOUNT, buf, routeOff, buf, stationOff, buf, dtOff, txFlags);
        JCSystem.commitTransaction();
        WalletCommands.sendLastRecord(a, apdu);
    }

    /** True nếu vé tháng còn hiệu lực vào {@code date} cho tuyến đã cho. */
    private static boolean passCovers(BusCardApplet a, byte[] route, short routeOff, byte[] date, short dateOff) {
        return passValidOn(a, date, dateOff) && (a.passType == PASS_INTERLINE
                || Util.arrayCompare(route, routeOff, a.passRoute, (short) 0, (short) 2) == 0);
    }

    /** True nếu thẻ có vé tháng (của tuyến bất kỳ) vẫn còn hiệu lực vào {@code date}. */
    private static boolean passValidOn(BusCardApplet a, byte[] date, short dateOff) {
        return a.passType != PASS_NONE && Util32.compare(date, dateOff, a.passExpiry, (short) 0) <= 0;
    }
}
