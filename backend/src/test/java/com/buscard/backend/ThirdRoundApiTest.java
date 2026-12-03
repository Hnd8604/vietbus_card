package com.buscard.backend;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.buscard.common.CardConstants;
import com.buscard.common.CardConstants.Category;
import com.buscard.common.CardConstants.TxType;
import com.fasterxml.jackson.databind.JsonNode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import org.junit.jupiter.api.Test;

/** Reproductions of the third verification round (Q5), each written before its fix. */
class ThirdRoundApiTest extends ApiTestSupport {

    private static final int PASS = CardConstants.FLAG_PASS_USED;

    private String anomaly(Card c, long counter) throws Exception {
        for (JsonNode t : get(ADMIN, "/api/transactions/card/" + c.id()).expect(200).body()) {
            if (t.path("txCounter").asLong() == counter) {
                return t.path("anomaly").isNull() ? null : t.path("anomaly").asText();
            }
        }
        throw new AssertionError("no tx " + counter);
    }

    private String banSource(Card c) throws Exception {
        JsonNode e = blacklistEntry(c.id());
        return e == null ? null : e.path("source").asText();
    }

    private static boolean has(String anomaly, String code) {
        return anomaly != null && java.util.List.of(anomaly.split(",")).contains(code);
    }

    // ------------------------------------------------------------------ P1

    /**
     * P1: a hidden flat tap-in (fare 0) clears the open distance trip on the holder's own reader, so the next tap-in
     * carries no penalty; the money missing across the gap cannot have paid any tap-out.
     */
    @Test
    void hiddenRecordCannotCloseAnOpenDistanceTripForFree() throws Exception {
        Card c = activeCard();
        topUp(c, 1, 100_000, 100_000).expect(200);                                         // #1
        LocalDateTime t = RECENT.plusMinutes(1);
        tx(c, 2, TxType.TAP_IN, 0, 100_000, 86, 8601, t, 0).expect(200);                   // #2 online, r86
        // #3 own reader: tapIn(1, 1, now, 0, 0, FLAT), hidden
        tx(c, 4, TxType.TAP_IN, 8_000, 92_000, 32, 3201, t.plusMinutes(2), 0).expect(200); // #4 own reader, r32
        tx(c, 5, TxType.TAP_IN, 7_000, 85_000, 1, 101, t.plusMinutes(3), 0).expect(200);   // #5 online, r1
        assertTrue(has(anomaly(c, 4), "FARE_MISMATCH"), "#4 " + anomaly(c, 4));
        assertEquals("FRAUD", banSource(c));
    }

    /** Honest: a real tap-out in the gap. */
    @Test
    void realTapOutInTheGapIsNotFraud() throws Exception {
        Card c = activeCard();
        topUp(c, 1, 100_000, 100_000).expect(200);
        LocalDateTime t = RECENT.plusMinutes(1);
        tx(c, 2, TxType.TAP_IN, 0, 100_000, 86, 8601, t, 0).expect(200);
        // #3 tap-out 8601 -> 8603 for 10,000, not yet delivered
        assertEquals("COUNTER_GAP", tx(c, 4, TxType.TAP_IN, 8_000, 82_000, 32, 3201, t.plusMinutes(2), 0)
                .expect(200).text("anomaly"));
        assertNull(blacklistEntry(c.id()));
        // the cheapest tap-out (5,000) also fits
        Card d = activeCard();
        topUp(d, 1, 100_000, 100_000).expect(200);
        tx(d, 2, TxType.TAP_IN, 0, 100_000, 86, 8601, t, 0).expect(200);
        assertEquals("COUNTER_GAP", tx(d, 4, TxType.TAP_IN, 8_000, 87_000, 32, 3201, t.plusMinutes(2), 0)
                .expect(200).text("anomaly"));
        assertNull(blacklistEntry(d.id()));
    }

    /** Honest: a tap-out and a top-up in the gap; the top-up voucher was signed but its record is missing. */
    @Test
    void topUpInTheGapIsAccountedFor() throws Exception {
        Card c = activeCard();
        topUp(c, 1, 10_000, 10_000).expect(200);
        LocalDateTime t = RECENT.plusMinutes(1);
        tx(c, 2, TxType.TAP_IN, 0, 10_000, 86, 8601, t, 0).expect(200);
        // #3 top-up 50,000 (signed), #4 tap-out 10,000: both missing; balance before #5 is 50,000
        authorizeTopUp(c, 50_000, t.plusMinutes(1));
        assertEquals("COUNTER_GAP", tx(c, 5, TxType.TAP_IN, 8_000, 42_000, 32, 3201, t.plusMinutes(3), 0)
                .expect(200).text("anomaly"));
        assertNull(blacklistEntry(c.id()));
        // without the voucher the same numbers mean a free ride
        Card d = activeCard();
        topUp(d, 1, 10_000, 10_000).expect(200);
        tx(d, 2, TxType.TAP_IN, 0, 10_000, 86, 8601, t, 0).expect(200);
        // balance went up across the gap with no top-up anyone signed
        assertTrue(has(tx(d, 5, TxType.TAP_IN, 8_000, 42_000, 32, 3201, t.plusMinutes(3), 0).expect(200)
                .text("anomaly"), "FARE_MISMATCH"));
        assertEquals("FRAUD", banSource(d));
    }

    /** Honest: the gap is later filled with the real tap-out; nothing is flagged or banned. */
    @Test
    void gapFilledLaterLeavesAnHonestCardAlone() throws Exception {
        Card c = activeCard();
        topUp(c, 1, 100_000, 100_000).expect(200);
        LocalDateTime t = RECENT.plusMinutes(1);
        tx(c, 2, TxType.TAP_IN, 0, 100_000, 86, 8601, t, 0).expect(200);
        tx(c, 4, TxType.TAP_IN, 8_000, 82_000, 32, 3201, t.plusMinutes(2), 0).expect(200);
        assertNull(tx(c, 3, TxType.TAP_OUT, 10_000, 90_000, 86, 8603, t.plusMinutes(1), 0).expect(200)
                .text("anomaly"));
        assertNull(anomaly(c, 4));
        assertNull(blacklistEntry(c.id()));
    }

    /** A distance trip on a pass needs no paid tap-out. */
    @Test
    void passCoveringTheOpenTripNeedsNoMoneyInTheGap() throws Exception {
        Card c = activeCard();
        topUp(c, 1, 500_000, 500_000).expect(200);
        buyPass(c, 2, 1, 86, 250_000, 250_000, PASS_TIME.toLocalDate().plusDays(30)).expect(200);
        LocalDateTime t = PASS_TIME.plusMinutes(1);
        tx(c, 3, TxType.TAP_IN, 0, 250_000, 86, 8601, t, PASS).expect(200);
        // #4 tap-out on the pass (0) missing
        assertEquals("COUNTER_GAP", tx(c, 5, TxType.TAP_IN, 8_000, 242_000, 32, 3201, t.plusMinutes(2), 0)
                .expect(200).text("anomaly"));
        assertNull(blacklistEntry(c.id()));
    }

    /** An elderly card rides free, so no amount across the gap is too small. */
    @Test
    void freeCategoryNeverFailsTheGapRule() throws Exception {
        Card c = activeCard(Category.ELDERLY);
        LocalDateTime t = RECENT.plusMinutes(1);
        tx(c, 1, TxType.TAP_IN, 0, 0, 86, 8601, t, 0).expect(200);
        assertEquals("COUNTER_GAP", tx(c, 3, TxType.TAP_IN, 0, 0, 32, 3201, t.plusMinutes(2), 0).expect(200)
                .text("anomaly"));
        assertNull(blacklistEntry(c.id()));
    }

    // ------------------------------------------------------------------ P2

    /** P2: a pass bought just after midnight, ridden on a terminal whose clock says 23:58 the day before. */
    @Test
    void slowClockJustBeforeThePurchaseIsFlaggedNotFraud() throws Exception {
        Card c = activeCard();
        topUp(c, 1, 500_000, 500_000).expect(200);
        LocalDateTime bought = LocalDate.now().atTime(0, 5);
        signPass(KIOSK, c, 1, 1, bought.toLocalDate().plusDays(30), 140_000, bought, null).expect(200);
        tx(c, 2, TxType.BUY_PASS, 140_000, 360_000, 1, 0, bought, 1).expect(200);
        LocalDateTime slow = bought.toLocalDate().minusDays(1).atTime(23, 58);
        assertEquals("PASS_NOT_FOUND", tx(c, 3, TxType.TAP_IN, 0, 360_000, 1, 101, slow, PASS).expect(200)
                .text("anomaly"));
        assertNull(blacklistEntry(c.id()));
        // more than 15 minutes before the purchase is still fraud
        Card d = activeCard();
        topUp(d, 1, 500_000, 500_000).expect(200);
        signPass(KIOSK, d, 1, 1, bought.toLocalDate().plusDays(30), 140_000, bought, null).expect(200);
        tx(d, 2, TxType.BUY_PASS, 140_000, 360_000, 1, 0, bought, 1).expect(200);
        assertEquals("PASS_NOT_FOUND", tx(d, 3, TxType.TAP_IN, 0, 360_000, 1, 101, bought.minusMinutes(16), PASS)
                .expect(200).text("anomaly"));
        assertEquals("FRAUD", banSource(d));
    }
}
