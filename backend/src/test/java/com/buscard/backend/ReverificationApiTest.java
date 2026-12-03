package com.buscard.backend;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.buscard.common.CardConstants;
import com.buscard.common.CardConstants.Category;
import com.buscard.common.CardConstants.TxType;
import com.fasterxml.jackson.databind.JsonNode;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpMethod;
import org.springframework.jdbc.core.JdbcTemplate;

/** Reproductions of the re-verification findings (Q4), each written before its fix. */
class ReverificationApiTest extends ApiTestSupport {

    private static final int PASS = CardConstants.FLAG_PASS_USED;

    @Autowired
    private JdbcTemplate jdbc;

    private JsonNode txAt(Card c, long counter) throws Exception {
        for (JsonNode t : get(ADMIN, "/api/transactions/card/" + c.id()).expect(200).body()) {
            if (t.path("txCounter").asLong() == counter) {
                return t;
            }
        }
        throw new AssertionError("no tx " + counter);
    }

    private String anomaly(Card c, long counter) throws Exception {
        JsonNode a = txAt(c, counter).path("anomaly");
        return a.isNull() ? null : a.asText();
    }

    private String banSource(Card c) throws Exception {
        JsonNode e = blacklistEntry(c.id());
        return e == null ? null : e.path("source").asText();
    }

    private static boolean has(String anomaly, String code) {
        return anomaly != null && java.util.List.of(anomaly.split(",")).contains(code);
    }

    // ------------------------------------------------------------------ N1

    /**
     * N1: the cardholder discards one record from their own reader; from then on every self-made tap-out
     * charging 0 must still be judged.
     */
    @Test
    void discardedRecordDoesNotSwitchOffFareChecks() throws Exception {
        Card c = activeCard();
        topUp(c, 1, 100_000, 100_000).expect(200);                                        // #1
        LocalDateTime t = RECENT.plusMinutes(1);
        tx(c, 2, TxType.TAP_IN, 0, 100_000, 86, 8601, t, 0).expect(200);                  // #2 online tap-in
        // #3 own reader: tapOut(86, last stop, now, 0), never posted
        tx(c, 4, TxType.TAP_IN, 0, 100_000, 1, 101, t.plusMinutes(2), 0).expect(200);     // #4 own reader, FLAT, 0
        long counter = 5;
        for (int i = 0; i < 3; i++) {
            tx(c, counter, TxType.TAP_IN, 0, 100_000, 86, 8601, t.plusMinutes(3 + 2L * i), 0).expect(200);
            tx(c, counter + 1, TxType.TAP_OUT, 0, 100_000, 86, 8607, t.plusMinutes(4 + 2L * i), 0).expect(200);
            counter += 2;
        }
        assertTrue(has(anomaly(c, 4), "FARE_MISMATCH"), "#4 " + anomaly(c, 4));
        for (long n : new long[] {6, 8, 10}) {
            assertTrue(has(anomaly(c, n), "FARE_MISMATCH"), "#" + n + " " + anomaly(c, n));
        }
        assertEquals("FRAUD", banSource(c));
    }

    @Test
    void tapOutWhoseTapInIsMissingIsJudgedByTheCheapestPossibleBoarding() throws Exception {
        Card c = activeCard();
        topUp(c, 1, 100_000, 100_000).expect(200);
        // #2 (the tap-in) never arrives; 5,000 is the fare for 0 stops, the least any boarding could cost
        assertEquals("COUNTER_GAP", tx(c, 3, TxType.TAP_OUT, 5_000, 95_000, 86, 8604, RECENT, 0).expect(200)
                .text("anomaly"));
        assertNull(blacklistEntry(c.id()));
        Card d = activeCard();
        topUp(d, 1, 100_000, 100_000).expect(200);
        assertTrue(has(tx(d, 3, TxType.TAP_OUT, 4_000, 96_000, 86, 8604, RECENT, 0).expect(200).text("anomaly"),
                "FARE_MISMATCH"));
        assertEquals("FRAUD", banSource(d));
    }

    @Test
    void penaltyWhoseForgottenTripIsMissingIsJudgedByTheSmallestPenalty() throws Exception {
        Card c = activeCard();
        topUp(c, 1, 100_000, 100_000).expect(200);
        // #2 tap-in of the forgotten trip is missing: route 86 is the only distance route (penalty 20,000)
        assertEquals("COUNTER_GAP", tx(c, 3, TxType.TAP_IN, 27_000, 73_000, 1, 101, RECENT, CardConstants.FLAG_PENALTY)
                .expect(200).text("anomaly"));
        Card d = activeCard();
        topUp(d, 1, 100_000, 100_000).expect(200);
        assertTrue(has(tx(d, 3, TxType.TAP_IN, 7_000, 93_000, 1, 101, RECENT, CardConstants.FLAG_PENALTY)
                .expect(200).text("anomaly"), "FARE_MISMATCH"));
        assertEquals("FRAUD", banSource(d));
    }

    @Test
    void passRideBehindAGapIsJudgedBySignedPassVouchers() throws Exception {
        Card c = activeCard();
        topUp(c, 1, 500_000, 500_000).expect(200);
        signPass(KIOSK, c, 1, 1, PASS_TIME.toLocalDate().plusDays(30), 140_000, PASS_TIME, null).expect(200);
        // #2, the purchase, is withheld; the ride under it is covered by what the issuer signed
        assertEquals("COUNTER_GAP", tx(c, 3, TxType.TAP_IN, 0, 360_000, 1, 101, PASS_TIME.plusMinutes(1), PASS)
                .expect(200).text("anomaly"));
        Card d = activeCard();
        topUp(d, 1, 500_000, 500_000).expect(200);
        assertTrue(has(tx(d, 3, TxType.TAP_IN, 0, 500_000, 1, 101, PASS_TIME.plusMinutes(1), PASS).expect(200)
                .text("anomaly"), "PASS_NOT_FOUND"));
        assertEquals("FRAUD", banSource(d));
    }

    @Test
    void gapUnfilledForThreeDaysIsReportedAsStaleButNotBanned() throws Exception {
        Card c = activeCard();
        topUp(c, 1, 100_000, 100_000).expect(200);
        tx(c, 3, TxType.TAP_IN, 7_000, 86_000, 1, 101, RECENT, 0).expect(200);
        tx(c, 4, TxType.TAP_IN, 7_000, 79_000, 1, 101, RECENT.plusMinutes(1), 0).expect(200);
        assertEquals("COUNTER_GAP", anomaly(c, 3));
        jdbc.update("update transactions set recorded_at = ? where card_id = ? and tx_counter = 3",
                Timestamp.from(Instant.now().minus(71, ChronoUnit.HOURS)), c.id());
        tx(c, 5, TxType.TAP_IN, 7_000, 72_000, 1, 101, RECENT.plusMinutes(2), 0).expect(200);
        assertEquals("COUNTER_GAP", anomaly(c, 3), "not stale before 72 hours");

        jdbc.update("update transactions set recorded_at = ? where card_id = ? and tx_counter = 3",
                Timestamp.from(Instant.now().minus(73, ChronoUnit.HOURS)), c.id());
        tx(c, 6, TxType.TAP_IN, 7_000, 65_000, 1, 101, RECENT.plusMinutes(3), 0).expect(200);
        assertEquals("COUNTER_GAP,COUNTER_GAP_STALE", anomaly(c, 3));
        assertNotNull(audit("COUNTER_GAP_STALE", c.id()));
        assertNull(blacklistEntry(c.id()));
        // filled at last: both flags go
        tx(c, 2, TxType.TAP_IN, 7_000, 93_000, 1, 101, RECENT.minusMinutes(1), 0).expect(200);
        assertNull(anomaly(c, 3));
    }

    // ------------------------------------------------------------------ N2 / L2

    /** N2: upgraded, then a legitimate tap in the same minute. */
    @Test
    void tapInTheMinuteOfAnUpgradeIsNotFraud() throws Exception {
        Card c = activeCard(Category.NORMAL);
        topUp(c, 1, 100_000, 100_000).expect(200);
        put(ADMIN, "/api/passengers/" + c.passengerId(), passengerBody("Nguyễn Văn A", Category.STUDENT)).expect(200);
        LocalDateTime sameMinute = LocalDateTime.now().truncatedTo(ChronoUnit.MINUTES);
        assertNull(tx(c, 2, TxType.TAP_IN, 3_500, 96_500, 1, 101, sameMinute, 0).expect(200).text("anomaly"));
        // a terminal whose clock is three minutes slow
        assertNull(tx(c, 3, TxType.TAP_IN, 3_500, 93_000, 1, 101, sameMinute.minusMinutes(3), 0).expect(200)
                .text("anomaly"));
        assertNull(blacklistEntry(c.id()));
    }

    /** L2: a correct online charge in the minute of a downgrade. */
    @Test
    void correctChargeInTheMinuteOfADowngradeIsNotFlagged() throws Exception {
        Card c = activeCard(Category.STUDENT);
        topUp(c, 1, 100_000, 100_000).expect(200);
        put(ADMIN, "/api/passengers/" + c.passengerId(), passengerBody("Nguyễn Văn A", Category.NORMAL)).expect(200);
        LocalDateTime sameMinute = LocalDateTime.now().truncatedTo(ChronoUnit.MINUTES);
        assertNull(tx(c, 2, TxType.TAP_IN, 7_000, 93_000, 1, 101, sameMinute, 0).expect(200).text("anomaly"));
    }

    /** Moves a category history entry back in time (the card was issued seconds ago). */
    private void backdate(Card c, String category, ChronoUnit unit, long amount) {
        jdbc.update("update card_category_history set since = ? where card_id = ? and category = ?",
                Timestamp.from(Instant.now().minus(amount, unit)), c.id(), category);
    }

    @Test
    void categoryWindowsAreTenMinutesForMismatchAndThirtyDaysToADayAfterForFraud() throws Exception {
        // downgraded 20 minutes ago (the history is moved back): the student fare now is outside ±10 minutes
        Card c = activeCard(Category.STUDENT);
        topUp(c, 1, 100_000, 100_000).expect(200);
        put(ADMIN, "/api/passengers/" + c.passengerId(), passengerBody("Nguyễn Văn A", Category.NORMAL)).expect(200);
        backdate(c, "STUDENT", ChronoUnit.DAYS, 1);
        backdate(c, "NORMAL", ChronoUnit.MINUTES, 20);
        LocalDateTime now = LocalDateTime.now().truncatedTo(ChronoUnit.MINUTES);
        assertEquals("FARE_MISMATCH", tx(c, 2, TxType.TAP_IN, 3_500, 96_500, 1, 101, now, 0).expect(200)
                .text("anomaly"));
        assertNull(blacklistEntry(c.id()), "a student within the last 30 days");
        // 8 minutes after the downgrade the student fare still matches
        Card near = activeCard(Category.STUDENT);
        topUp(near, 1, 100_000, 100_000).expect(200);
        put(ADMIN, "/api/passengers/" + near.passengerId(), passengerBody("Nguyễn Văn A", Category.NORMAL))
                .expect(200);
        backdate(near, "STUDENT", ChronoUnit.DAYS, 1);
        backdate(near, "NORMAL", ChronoUnit.MINUTES, 8);
        assertNull(tx(near, 2, TxType.TAP_IN, 3_500, 96_500, 1, 101, now, 0).expect(200).text("anomaly"));

        // a student fare 20 minutes before an upgrade: outside ±10 minutes but within 24 hours, so no fraud
        Card d = activeCard(Category.NORMAL);
        topUp(d, 1, 100_000, 100_000).expect(200);
        put(ADMIN, "/api/passengers/" + d.passengerId(), passengerBody("Nguyễn Văn A", Category.STUDENT)).expect(200);
        assertEquals("FARE_MISMATCH", tx(d, 2, TxType.TAP_IN, 3_500, 96_500, 1, 101, now.minusMinutes(20), 0)
                .expect(200).text("anomaly"));
        assertNull(blacklistEntry(d.id()));
        // but nothing excuses less than the cheapest fare of any category it had
        assertEquals("FARE_MISMATCH", tx(d, 3, TxType.TAP_IN, 1_000, 95_500, 1, 101, now, 0).expect(200)
                .text("anomaly"));
        assertEquals("FRAUD", banSource(d));
    }

    // ------------------------------------------------------------------ N3

    /** N3: a kiosk signing a purchase dated a year ahead. */
    @Test
    void issuerRefusesPayloadsDatedAheadOfTheServer() throws Exception {
        Card c = activeCard();
        topUp(c, 1, 500_000, 500_000).expect(200);
        LocalDateTime ahead = LocalDateTime.now().plusYears(1);
        signPass(KIOSK, c, 1, 1, ahead.toLocalDate().plusDays(30), 140_000, ahead, null).expect(409);
        sign(KIOSK, c.id(), CardConstants.INS_TOP_UP, topUpPayload(10_000, ahead), null).expect(409);
        LocalDateTime sixMinutes = LocalDateTime.now().plusMinutes(6).truncatedTo(ChronoUnit.MINUTES).plusMinutes(1);
        sign(KIOSK, c.id(), CardConstants.INS_TOP_UP, topUpPayload(10_000, sixMinutes), null).expect(409);
        LocalDateTime soon = LocalDateTime.now().plusMinutes(3);
        sign(KIOSK, c.id(), CardConstants.INS_TOP_UP, topUpPayload(10_000, soon), null).expect(200);
        signPass(KIOSK, c, 1, 1, soon.toLocalDate().plusDays(30), 140_000, soon, null).expect(200);
    }

    @Test
    void passDoesNotCoverRidesBeforeItsPurchaseDate() throws Exception {
        Card c = activeCard();
        LocalDateTime bought = LocalDate.now().minusDays(2).atTime(10, 0);
        // Q7: the card's first record is dated before the rides, not after them (that would be TIME_REGRESSION)
        authorizeTopUp(c, 500_000, bought.minusDays(2));
        tx(c, 1, TxType.TOP_UP, 500_000, 500_000, 0, 0, bought.minusDays(2), 0).expect(200);
        signPass(KIOSK, c, 1, 1, bought.toLocalDate().plusDays(30), 140_000, bought, null).expect(200);
        tx(c, 2, TxType.BUY_PASS, 140_000, 360_000, 1, 0, bought, 1).expect(200);
        assertNull(tx(c, 3, TxType.TAP_IN, 0, 360_000, 1, 101, bought.plusHours(1), PASS).expect(200).text("anomaly"));
        assertTrue(has(tx(c, 4, TxType.TAP_IN, 0, 360_000, 1, 101, bought.minusDays(1), PASS).expect(200)
                .text("anomaly"), "PASS_NOT_FOUND"));
    }

    // ------------------------------------------------------------------ L3

    /** L3: a holder session works only with the login session that opened it. */
    @Test
    void holderSessionIsBoundToTheLoginThatOpenedIt() throws Exception {
        Card c = activeCard();
        asHolderOf(c, 0);
        get(KIOSK, "/api/passengers/" + c.passengerId()).expect(200);
        String otherLogin = login("kiosk", "kiosk123").expect(200).text("token");
        callWithToken(otherLogin, HttpMethod.GET, "/api/passengers/" + c.passengerId(), null).expect(403);
        assertTrue(callWithToken(otherLogin, HttpMethod.GET, "/api/cards/" + c.id(), null).expect(200)
                .at("passengerName").isNull());
        get(KIOSK, "/api/passengers/" + c.passengerId()).expect(200);
    }

    // ------------------------------------------------------------------ revenue

    @Test
    void unauthorizedPassIsNotRevenue() throws Exception {
        Card c = activeCard();
        LocalDateTime day = LocalDateTime.of(2025, 9, 3, 10, 0);
        authorizeTopUp(c, 500_000, day);
        tx(c, 1, TxType.TOP_UP, 500_000, 500_000, 0, 0, day, 0).expect(200);
        assertEquals("UNAUTHORIZED_PASS", tx(c, 2, TxType.BUY_PASS, 140_000, 360_000, 1, 0, day.plusMinutes(1), 1)
                .expect(200).text("anomaly"));
        Reply s = get(ADMIN, "/api/reports/summary?from=2025-09-03&to=2025-09-03").expect(200);
        assertEquals(0, s.num("passRevenue"));
        for (JsonNode row : get(ADMIN, "/api/reports/revenue?from=2025-09-03&to=2025-09-03").expect(200).body()) {
            assertEquals(0, row.path("passRevenue").asLong(), row.toString());
        }
    }
}
