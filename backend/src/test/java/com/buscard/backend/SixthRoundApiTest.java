package com.buscard.backend;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.buscard.backend.spec.MutableClock;
import com.buscard.backend.spec.SpecClockConfig;
import com.buscard.common.CardConstants;
import com.buscard.common.CardConstants.TxType;
import com.fasterxml.jackson.databind.JsonNode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpMethod;

/**
 * Reproductions of the sixth verification round (Q9), each written before its fix: a terminal running fast on the
 * last day of a monthly pass (R6-1), and a tap-out past midnight that arrives before its tap-in (R6-2).
 */
@Import(SpecClockConfig.class)
class SixthRoundApiTest extends ApiTestSupport {

    private static final int PASS = CardConstants.FLAG_PASS_USED;

    @Autowired
    private MutableClock clock;

    @AfterEach
    void resetClock() {
        clock.reset();
    }

    // ------------------------------------------------------------------ helpers

    /** Logs in at the current (possibly frozen) clock, so the token is valid at that time. */
    private String fresh(String user) throws Exception {
        return login(user, user + "123").expect(200).text("token");
    }

    private Reply postNow(Card card, long counter, TxType type, long amount, long balanceAfter, int route, int station,
                       LocalDateTime time, int flags) throws Exception {
        return callWithToken(fresh(TERMINAL), HttpMethod.POST, "/api/transactions",
                signed(card, raw(card, counter, type, amount, balanceAfter, route, station, time, flags)));
    }

    private String anomaly(Card c, long counter) throws Exception {
        for (JsonNode t : callWithToken(fresh(ADMIN), HttpMethod.GET, "/api/transactions/card/" + c.id(), null)
                .expect(200).body()) {
            if (t.path("txCounter").asLong() == counter) {
                return t.path("anomaly").isNull() ? null : t.path("anomaly").asText();
            }
        }
        throw new AssertionError("no tx " + counter);
    }

    private String banSource(Card c) throws Exception {
        for (JsonNode e : callWithToken(fresh(TERMINAL), HttpMethod.GET, "/api/blacklist", null).expect(200)
                .body()) {
            if (e.path("cardId").asText().equals(c.id())) {
                return e.path("source").asText();
            }
        }
        return null;
    }

    private static boolean has(String anomaly, String code) {
        return anomaly != null && List.of(anomaly.split(",")).contains(code);
    }

    /**
     * A card topped up with 500 000 an hour before {@code bought}, then an interline pass (280 000, issuer signed)
     * bought at {@code bought} valid until {@code expiry}: balance 220 000 after counter 2.
     */
    private Card passCard(LocalDateTime bought, LocalDate expiry) throws Exception {
        Card c = activeCard();
        authorizeTopUp(c, 500_000, bought.minusHours(1));
        tx(c, 1, TxType.TOP_UP, 500_000, 500_000, 0, 0, bought.minusHours(1), 0).expect(200);
        signPass(KIOSK, c, 2, 0, expiry, 280_000, bought, null).expect(200);
        assertNull(tx(c, 2, TxType.BUY_PASS, 280_000, 220_000, 0, 0, bought, 2).expect(200).text("anomaly"));
        return c;
    }

    /** The last day of a pass bought 25 days ago: five days back. */
    private static LocalDate lastDay() {
        return LocalDate.now().minusDays(5);
    }

    private static LocalDateTime boughtFor(LocalDate lastDay) {
        return lastDay.minusDays(20).atTime(10, 0);
    }

    // ------------------------------------------------------------------ R6-1: fast terminal at pass expiry

    /**
     * Terminal A runs 20 minutes fast and is offline: at 23:50 on the last day it writes 00:10 the next day and
     * charges the fare (honest by its clock). At 23:55 terminal B, on time, lets the pass ride.
     */
    @Test
    void fastTerminalOnThePassLastDayIsNotFraud() throws Exception {
        LocalDate e = lastDay();
        Card c = passCard(boughtFor(e), e);
        assertNull(tx(c, 3, TxType.TAP_IN, 7_000, 213_000, 1, 101, e.plusDays(1).atTime(0, 10), 0).expect(200)
                .text("anomaly"));
        String a4 = tx(c, 4, TxType.TAP_IN, 0, 213_000, 32, 3201, e.atTime(23, 55), PASS).expect(200)
                .text("anomaly");
        assertTrue(has(a4, "PASS_NOT_FOUND"), "#4 " + a4);
        assertFalse(has(a4, "TIME_REGRESSION"), "#4 " + a4);
        assertNull(banSource(c));
    }

    /** The same, with B's record first (gap) and A's filling the gap afterwards. */
    @Test
    void fastTerminalArrivingOutOfOrderIsNotFraud() throws Exception {
        LocalDate e = lastDay();
        Card c = passCard(boughtFor(e), e);
        String first = tx(c, 4, TxType.TAP_IN, 0, 213_000, 32, 3201, e.atTime(23, 55), PASS).expect(200)
                .text("anomaly");
        assertFalse(has(first, "PASS_NOT_FOUND"), "#4 " + first);
        assertNull(banSource(c));
        assertNull(tx(c, 3, TxType.TAP_IN, 7_000, 213_000, 1, 101, e.plusDays(1).atTime(0, 10), 0).expect(200)
                .text("anomaly"));
        String after = anomaly(c, 4);
        assertTrue(has(after, "PASS_NOT_FOUND"), "#4 " + after);
        assertNull(banSource(c));
    }

    /** With the server clock running: B posts at 23:56 on the last day, A uploads at 08:00 the next morning. */
    @Test
    void fastTerminalWithTheServerClockRunningIsNotFraud() throws Exception {
        LocalDate e = LocalDate.now().plusDays(3);
        Card c = passCard(RECENT, e);
        clock.freezeAt(e.atTime(23, 56));
        assertFalse(has(postNow(c, 4, TxType.TAP_IN, 0, 213_000, 32, 3201, e.atTime(23, 55), PASS).expect(200)
                .text("anomaly"), "PASS_NOT_FOUND"));
        assertNull(banSource(c));
        clock.freezeAt(e.plusDays(1).atTime(8, 0));
        postNow(c, 3, TxType.TAP_IN, 7_000, 213_000, 1, 101, e.plusDays(1).atTime(0, 10), 0).expect(200);
        String after = anomaly(c, 4);
        assertTrue(has(after, "PASS_NOT_FOUND"), "#4 " + after);
        assertNull(banSource(c));
    }

    /**
     * A distance trip on the fast terminal: boards 23:40 on the last day (pass), alights at 00:05 the next day
     * (free by the boarding day); then B on time at 23:55.
     */
    @Test
    void fastTerminalDistanceTripThenOnTimeRideIsNotFraud() throws Exception {
        LocalDate e = lastDay();
        Card c = passCard(boughtFor(e), e);
        assertNull(tx(c, 3, TxType.TAP_IN, 0, 220_000, 86, 8601, e.atTime(23, 40), PASS).expect(200)
                .text("anomaly"));
        assertNull(tx(c, 4, TxType.TAP_OUT, 0, 220_000, 86, 8607, e.plusDays(1).atTime(0, 5), PASS).expect(200)
                .text("anomaly"));
        String a5 = tx(c, 5, TxType.TAP_IN, 0, 220_000, 1, 101, e.atTime(23, 55), PASS).expect(200)
                .text("anomaly");
        assertTrue(has(a5, "PASS_NOT_FOUND"), "#5 " + a5);
        assertNull(banSource(c));
    }

    /** A terminal 7 hours ahead (wrong time zone), offline: ride at 18:00 shows 01:00 the next day. */
    @Test
    void terminalSevenHoursAheadIsNotFraud() throws Exception {
        LocalDate e = lastDay();
        Card c = passCard(boughtFor(e), e);
        tx(c, 3, TxType.TAP_IN, 7_000, 213_000, 1, 101, e.plusDays(1).atTime(1, 0), 0).expect(200);
        String a4 = tx(c, 4, TxType.TAP_IN, 0, 213_000, 32, 3201, e.atTime(20, 0), PASS).expect(200)
                .text("anomaly");
        assertTrue(has(a4, "PASS_NOT_FOUND"), "#4 " + a4);
        assertNull(banSource(c));
    }

    /**
     * The fast terminal makes the distance boarding look late, and its free tap-out is withheld: the tap-out may
     * have been free by the boarding day, so the money across the gap is not short.
     */
    @Test
    void fastTerminalBeforeAFreeTapOutInAGapIsNotFraud() throws Exception {
        LocalDate e = lastDay();
        Card c = passCard(boughtFor(e), e);
        tx(c, 3, TxType.TAP_IN, 7_000, 213_000, 1, 101, e.plusDays(1).atTime(0, 10), 0).expect(200);
        tx(c, 4, TxType.TAP_IN, 0, 213_000, 86, 8601, e.atTime(23, 55), PASS).expect(200);
        // #5: tap-out on route 86 at 00:20, free by the boarding day, not uploaded yet
        String a6 = tx(c, 6, TxType.TAP_IN, 7_000, 206_000, 1, 101, e.plusDays(1).atTime(0, 40), 0).expect(200)
                .text("anomaly");
        assertFalse(has(a6, "FARE_MISMATCH"), "#6 " + a6);
        assertNull(banSource(c));
    }

    /** Control: a pass ride dated more than 24 hours before a record the card made earlier is still fraud. */
    @Test
    void passRideDatedBackMoreThanADayIsStillFraud() throws Exception {
        LocalDate e = lastDay();
        Card c = passCard(boughtFor(e), e);
        tx(c, 3, TxType.TAP_IN, 7_000, 213_000, 1, 101, e.plusDays(1).atTime(23, 55), 0).expect(200);
        String a4 = tx(c, 4, TxType.TAP_IN, 0, 213_000, 32, 3201, e.atTime(23, 0), PASS).expect(200)
                .text("anomaly");
        assertTrue(has(a4, "PASS_NOT_FOUND"), "#4 " + a4);
        assertTrue(has(a4, "TIME_REGRESSION"), "#4 " + a4);
        assertEquals("FRAUD", banSource(c));
    }

    /** Control: a ride the pass never covered stays fraud, however little the clocks disagree. */
    @Test
    void passRideAfterTheLastDayIsStillFraud() throws Exception {
        LocalDate e = lastDay();
        Card c = passCard(boughtFor(e), e);
        tx(c, 3, TxType.TAP_IN, 7_000, 213_000, 1, 101, e.plusDays(1).atTime(0, 10), 0).expect(200);
        String a4 = tx(c, 4, TxType.TAP_IN, 0, 213_000, 32, 3201, e.plusDays(1).atTime(0, 5), PASS).expect(200)
                .text("anomaly");
        assertTrue(has(a4, "PASS_NOT_FOUND"), "#4 " + a4);
        assertEquals("FRAUD", banSource(c));
    }

    // ------------------------------------------------------------------ R6-2: midnight tap-out before its tap-in

    /**
     * Boards route 86 at 23:50 on the pass's last day, alights at 00:10 the next day (free by the boarding day); the
     * tap-out reaches the backend first.
     */
    @Test
    void midnightTapOutBeforeItsTapInIsNotFraud() throws Exception {
        LocalDate e = lastDay();
        Card c = passCard(boughtFor(e), e);
        String first = tx(c, 4, TxType.TAP_OUT, 0, 220_000, 86, 8607, e.plusDays(1).atTime(0, 10), PASS)
                .expect(200).text("anomaly");
        assertFalse(has(first, "PASS_NOT_FOUND"), "#4 " + first);
        assertNull(banSource(c));
        assertNull(tx(c, 3, TxType.TAP_IN, 0, 220_000, 86, 8601, e.atTime(23, 50), PASS).expect(200)
                .text("anomaly"));
        assertNull(anomaly(c, 4));
        assertNull(banSource(c));
    }

    /** Control: the tap-in arrives later and shows the trip began after the pass ran out: judged again, caught. */
    @Test
    void midnightTapOutWhoseTapInWasAfterExpiryIsFraudOnceItArrives() throws Exception {
        LocalDate e = lastDay();
        Card c = passCard(boughtFor(e), e);
        String first = tx(c, 4, TxType.TAP_OUT, 0, 220_000, 86, 8607, e.plusDays(1).atTime(0, 10), PASS)
                .expect(200).text("anomaly");
        assertFalse(has(first, "PASS_NOT_FOUND"), "#4 " + first);
        assertNull(banSource(c));
        tx(c, 3, TxType.TAP_IN, 0, 220_000, 86, 8601, e.plusDays(1).atTime(0, 2), 0).expect(200);
        String after = anomaly(c, 4);
        assertTrue(has(after, "PASS_NOT_FOUND"), "#4 " + after);
        assertEquals("FRAUD", banSource(c));
    }

    /** Control: a lone tap-out more than 24 hours after the pass's last day has no boarding the pass could cover. */
    @Test
    void loneTapOutMoreThanADayAfterExpiryIsFraud() throws Exception {
        LocalDate e = lastDay();
        Card c = passCard(boughtFor(e), e);
        String a4 = tx(c, 4, TxType.TAP_OUT, 0, 220_000, 86, 8607, e.plusDays(2).atTime(0, 10), PASS)
                .expect(200).text("anomaly");
        assertTrue(has(a4, "PASS_NOT_FOUND"), "#4 " + a4);
        assertEquals("FRAUD", banSource(c));
    }
}
