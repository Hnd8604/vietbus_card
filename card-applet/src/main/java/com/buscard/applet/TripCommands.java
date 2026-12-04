package com.buscard.applet;

import javacard.framework.APDU;
import javacard.framework.ISO7816;
import javacard.framework.ISOException;
import javacard.framework.JCSystem;
import javacard.framework.Util;

/**
 * Boarding and alighting: TAP_IN and TAP_OUT. No PIN, for speed. FLAT routes charge at tap-in, DISTANCE routes at
 * tap-out; a valid monthly pass on the route makes the ride free; a forgotten tap-out is charged a penalty.
 */
final class TripCommands implements AppletConstants {

    private TripCommands() {
    }

    /**
     * Data: route(2) station(2) dateTime(6) fare(4) penalty(4) routeMode(1) = 19 bytes.
     * <ul>
     *   <li>FLAT route: {@code fare} is charged now (unless covered by a monthly pass).</li>
     *   <li>DISTANCE route: nothing charged now; {@code fare} is the minimum balance required to board.</li>
     *   <li>If the previous distance trip was never closed, {@code penalty} (max fare of that route) is charged.</li>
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

        // FLAG_PASS_USED describes only this ride; FLAG_PENALTY marks the penalty of a forgotten trip.
        byte txFlags = 0;
        Util.arrayFillNonAtomic(scratch, S_AMOUNT, AMOUNT_LEN, (byte) 0); // penalty, then amount charged now
        // The forgotten trip is judged on its own boarding date, not on the date of this tap.
        if (a.onBoard != 0 && !passCovers(a, a.tripRoute, (short) 0, a.tripTime, (short) 0)) {
            Util.arrayCopyNonAtomic(buf, penaltyOff, scratch, S_AMOUNT, AMOUNT_LEN);
            txFlags |= FLAG_PENALTY;
        }
        boolean covered = passCovers(a, buf, routeOff, buf, dtOff);
        if (covered) {
            txFlags |= FLAG_PASS_USED;
        }
        // required = penalty + (fare if not covered); for DISTANCE the fare is only a balance check.
        Util.arrayCopyNonAtomic(scratch, S_AMOUNT, scratch, S_AMOUNT2, AMOUNT_LEN);
        boolean overflow = !covered && Util32.add(scratch, S_AMOUNT, buf, fareOff, scratch, S_AMOUNT2);
        if (overflow || Util32.compare(a.balance, (short) 0, scratch, S_AMOUNT2) < 0) {
            // "Wrong route" only when the pass is valid today but not here and the penalty alone is affordable,
            // i.e. the pass would have made this ride possible.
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

    /** Data: route(2) station(2) dateTime(6) fare(4) = 14 bytes. Closes an open DISTANCE trip. */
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
        // Coverage is decided by the boarding date, as for a forgotten tap-out: a trip boarded on the pass's
        // last day stays free when it is closed after midnight.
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

    /** True if a monthly pass is valid on {@code date} for the given route. */
    private static boolean passCovers(BusCardApplet a, byte[] route, short routeOff, byte[] date, short dateOff) {
        return passValidOn(a, date, dateOff) && (a.passType == PASS_INTERLINE
                || Util.arrayCompare(route, routeOff, a.passRoute, (short) 0, (short) 2) == 0);
    }

    /** True if the card holds a monthly pass (of any route) that is still valid on {@code date}. */
    private static boolean passValidOn(BusCardApplet a, byte[] date, short dateOff) {
        return a.passType != PASS_NONE && Util32.compare(date, dateOff, a.passExpiry, (short) 0) <= 0;
    }
}
