package com.buscard.applet;

import static com.buscard.applet.CardFixture.DISTANCE_ROUTE;
import static com.buscard.applet.CardFixture.ISSUER;
import static com.buscard.applet.CardFixture.NOW;
import static com.buscard.applet.CardFixture.PIN;
import static com.buscard.applet.CardFixture.TODAY;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.buscard.common.CardConstants.PassType;
import com.buscard.common.CardConstants.RouteMode;
import com.buscard.common.TxRecord;
import java.time.LocalDate;
import org.junit.jupiter.api.Test;

/** TAP_OUT judges monthly-pass coverage by the trip's boarding date, the same rule as a forgotten tap-out. */
class TapOutBoardingDateTest {

    private static CardFixture withPass(LocalDate expiry, long balanceLeft) {
        CardFixture f = CardFixture.activeWithBalance(100_000 + balanceLeft);
        f.client.verifyPin(PIN);
        f.client.buyPass(ISSUER, PassType.SINGLE_ROUTE, DISTANCE_ROUTE, expiry, 100_000, NOW);
        f.client.select();
        return f;
    }

    @Test
    void aTripBoardedOnThePassesLastDayIsFreeWhenClosedAfterMidnight() {
        LocalDate expiry = TODAY.plusDays(30);
        CardFixture f = withPass(expiry, 20_000);
        assertTrue(f.tapDistance(DISTANCE_ROUTE, 5_000, expiry.atTime(23, 50)).passUsed());
        TxRecord out = f.client.tapOut(DISTANCE_ROUTE, 6, expiry.plusDays(1).atTime(0, 20), 9_000);
        assertEquals(0, out.amount());
        assertTrue(out.passUsed());
        assertEquals(20_000, out.balanceAfter());
    }

    @Test
    void aTripBoardedAfterThePassExpiredIsCharged() {
        LocalDate expiry = TODAY.plusDays(30);
        CardFixture f = withPass(expiry, 20_000);
        assertFalse(f.tapDistance(DISTANCE_ROUTE, 5_000, expiry.plusDays(1).atTime(0, 5)).passUsed());
        TxRecord out = f.client.tapOut(DISTANCE_ROUTE, 6, expiry.plusDays(1).atTime(0, 30), 9_000);
        assertEquals(9_000, out.amount());
        assertFalse(out.passUsed());
        assertEquals(11_000, out.balanceAfter());
    }

    @Test
    void closingAndForgettingAnEndOfPassTripCostTheSame() {
        LocalDate expiry = TODAY.plusDays(30);
        CardFixture closed = withPass(expiry, 20_000);
        closed.tapDistance(DISTANCE_ROUTE, 5_000, expiry.atTime(23, 50));
        long paidClosing = closed.client.tapOut(DISTANCE_ROUTE, 6, expiry.plusDays(1).atTime(0, 20), 9_000).amount();

        CardFixture forgotten = withPass(expiry, 20_000);
        forgotten.tapDistance(DISTANCE_ROUTE, 5_000, expiry.atTime(23, 50));
        TxRecord next = forgotten.client.tapIn(DISTANCE_ROUTE, 1, expiry.plusDays(1).atTime(8, 0), 5_000, 15_000,
                RouteMode.DISTANCE);
        assertFalse(next.penaltyApplied());
        assertEquals(paidClosing, next.amount());
    }
}
