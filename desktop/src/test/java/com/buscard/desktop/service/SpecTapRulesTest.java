package com.buscard.desktop.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.buscard.common.BusCardClient;
import com.buscard.common.CardConstants.CardState;
import com.buscard.common.CardConstants.Category;
import com.buscard.common.CardConstants.PassType;
import com.buscard.common.CardInfo;
import com.buscard.common.IssuerAuthority;
import com.buscard.desktop.service.TerminalService.TapResult;
import com.buscard.desktop.service.TransactionService.Status;
import com.buscard.desktop.support.SpecSupport;
import java.security.interfaces.RSAPublicKey;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.function.Supplier;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * Spec 5, 6, 7 end to end on real simulated cards. Expected fares follow the backend fare contract
 * (GET /api/fares/quote, FareService): NORMAL 100 %, STUDENT 50 %, ELDERLY and DISABLED 0 % of single rides; FLAT charges
 * the base fare at tap-in; DISTANCE needs the base fare to board and charges min(max, base + stops x perStation) at
 * tap-out; an unclosed DISTANCE trip costs the discounted maximum fare of its route.
 */
class SpecTapRulesTest extends SpecSupport {

    private int seq;

    @BeforeEach
    void route99() {
        addCappedRoute();
    }

    private static long pct(Category c) {
        return switch (c) {
            case NORMAL -> 100;
            case STUDENT -> 50;
            case ELDERLY, DISABLED -> 0;
        };
    }

    private static long disc(long amount, Category c) {
        return amount * pct(c) / 100;
    }

    private BusCardClient card(Category c, long balance) {
        return issued("C" + (++seq), c, balance);
    }

    // ------------------------------------------------------------------ exact balance and one dong short

    static Stream<Arguments> boardingCases() {
        // route, base fare
        return Stream.of(Category.NORMAL, Category.STUDENT).flatMap(c -> Stream.of(
                Arguments.of(c, 1, 7_000L), Arguments.of(c, 32, 8_000L), Arguments.of(c, 86, 5_000L),
                Arguments.of(c, 99, 4_000L)));
    }

    @ParameterizedTest(name = "{0} route {1}")
    @MethodSource("boardingCases")
    void exactBalanceBoardsAndOneDongShortIsRefused(Category c, int routeId, long base) {
        long fare = disc(base, c);
        boolean flat = route(routeId).mode() == com.buscard.common.CardConstants.RouteMode.FLAT;

        BusCardClient exact = card(c, fare);
        TapResult ok = in(exact, routeId, 0, AT);
        assertTrue(ok.accepted(), ok.message());
        assertEquals(flat ? fare : 0, ok.charged());
        assertEquals(flat ? 0 : fare, ok.balance().longValue());
        assertEquals(flat ? 0 : fare, info().balance());
        assertEquals(!flat, info().onBoard());
        assertEquals(Status.ACCEPTED, ok.outcome().status());

        BusCardClient shortBy1 = card(c, fare - 1);
        CardInfo before = info();
        TapResult no = in(shortBy1, routeId, 0, AT);
        assertRefused(no, before, info());
        assertEquals("Số dư không đủ", no.message());
        assertTrue(no.lowBalance());
        assertFalse(no.alert(), "plain lack of money is not a fraud alert");
    }

    @ParameterizedTest
    @EnumSource(value = Category.class, names = {"ELDERLY", "DISABLED"})
    void freeCategoriesRideWithAnEmptyWallet(Category c) {
        BusCardClient card = card(c, 0);
        TapResult flat = in(card, 1, 0, AT);
        assertTrue(flat.accepted(), flat.message());
        assertEquals(0, flat.charged());
        assertTrue(in(card, 86, 0, AT.plusMinutes(5)).accepted());
        TapResult closed = out(card, 86, 6, AT.plusMinutes(40));
        assertTrue(closed.accepted(), closed.message());
        assertEquals(0, closed.charged());
        assertEquals(3, info().txCounter(), "every ride is still recorded on the chip");
        assertEquals(3, server.accepted.keySet().stream().filter(k -> k.startsWith("C1#")).count());
    }

    // ------------------------------------------------------------------ distance fares at tap-out

    static Stream<Arguments> distanceCases() {
        return Stream.of(Category.values()).flatMap(c -> Stream.of(
                Arguments.of(c, 86, 0, 0, 5_000L), Arguments.of(c, 86, 0, 3, 12_500L),
                Arguments.of(c, 86, 6, 0, 20_000L), Arguments.of(c, 86, 2, 3, 7_500L),
                Arguments.of(c, 99, 0, 1, 7_000L), Arguments.of(c, 99, 0, 3, 13_000L),
                Arguments.of(c, 99, 0, 4, 15_000L) /* 16.000 capped */));
    }

    @ParameterizedTest(name = "{0} route {1}: {2} -> {3}")
    @MethodSource("distanceCases")
    void distanceFareIsChargedAtTapOutWithDiscountAndCap(Category c, int routeId, int from, int to, long raw) {
        long fare = disc(raw, c);
        BusCardClient card = card(c, 100_000);
        TapResult board = in(card, routeId, from, AT);
        assertTrue(board.accepted(), board.message());
        assertEquals(0, board.charged(), "DISTANCE charges nothing at tap-in");
        TapResult alight = out(card, routeId, to, AT.plusMinutes(25));
        assertTrue(alight.accepted(), alight.message());
        assertEquals(fare, alight.charged());
        assertEquals(100_000 - fare, alight.balance().longValue());
        assertEquals(100_000 - fare, info().balance());
        assertFalse(info().onBoard());
        assertLedger("C1", info());
    }

    @ParameterizedTest
    @EnumSource(value = Category.class, names = {"NORMAL", "STUDENT"})
    void tapOutWithExactBalanceAndOneDongShort(Category c) {
        long fare = disc(12_500, c);
        BusCardClient exact = card(c, fare);
        assertTrue(in(exact, 86, 0, AT).accepted());
        TapResult ok = out(exact, 86, 3, AT.plusMinutes(20));
        assertTrue(ok.accepted(), ok.message());
        assertEquals(0, ok.balance().longValue());

        BusCardClient shortBy1 = card(c, fare - 1);
        assertTrue(in(shortBy1, 86, 0, AT).accepted());
        CardInfo before = info();
        TapResult no = out(shortBy1, 86, 3, AT.plusMinutes(20));
        assertRefused(no, before, info());
        assertTrue(info().onBoard(), "the trip stays open until it is paid");
        app.kiosk.topUp(shortBy1, "1000", PIN, AT.plusMinutes(21));
        TapResult paid = out(shortBy1, 86, 3, AT.plusMinutes(22));
        assertTrue(paid.accepted(), paid.message());
        assertEquals(fare, paid.charged());
        assertEquals(999, info().balance());
        assertLedger("C2", info());
    }

    // ------------------------------------------------------------------ penalties

    static Stream<Arguments> penaltyCases() {
        // forgotten route, next route, raw penalty (max fare of the forgotten route), raw money needed now
        return Stream.of(Category.NORMAL, Category.STUDENT).flatMap(c -> Stream.of(
                Arguments.of(c, 86, 1, 20_000L, 7_000L, true), Arguments.of(c, 86, 99, 20_000L, 4_000L, false),
                Arguments.of(c, 99, 86, 15_000L, 5_000L, false), Arguments.of(c, 99, 32, 15_000L, 8_000L, true)));
    }

    @ParameterizedTest(name = "{0}: forgot {1}, boards {2}")
    @MethodSource("penaltyCases")
    void forgottenTapOutCostsTheDiscountedMaxFareOfThatRoute(Category c, int forgot, int next, long rawPenalty,
                                                             long rawFare, boolean nextFlat) {
        long penalty = disc(rawPenalty, c);
        long fare = disc(rawFare, c);
        long needed = penalty + fare;

        BusCardClient exact = card(c, needed);
        assertTrue(in(exact, forgot, 0, AT).accepted(), "boarding a DISTANCE route charges nothing");
        // The passenger never taps out; the balance is exactly what the next boarding needs.
        TapResult ok = in(exact, next, 0, AT.plusHours(2));
        assertTrue(ok.accepted(), ok.message());
        assertTrue(ok.penalty());
        assertEquals(nextFlat ? needed : penalty, ok.charged());
        assertEquals(nextFlat ? 0 : fare, info().balance());
        assertEquals(!nextFlat, info().onBoard());
        assertLedger("C1", info());

        BusCardClient shortBy1 = card(c, needed - 1);
        assertTrue(in(shortBy1, forgot, 0, AT).accepted());
        CardInfo before = info();
        TapResult no = in(shortBy1, next, 0, AT.plusHours(2));
        assertRefused(no, before, info());
        assertEquals(forgot, info().tripRoute(), "the forgotten trip is still the open one");
        assertTrue(no.notes().stream().anyMatch(n -> n.contains("quên quẹt xuống")), no.notes().toString());
    }

    @Test
    void openTripCoveredByAnInterlinePassIsNotPenalized() {
        BusCardClient card = card(Category.NORMAL, 400_000);
        app.kiosk.buyPass(card, app.kiosk.planPass(card, PassType.INTERLINE, null, TODAY), false, PIN, AT);
        long left = info().balance();
        assertTrue(in(card, 86, 0, AT.plusMinutes(1)).accepted());
        TapResult next = in(card, 1, 0, AT.plusHours(1));
        assertTrue(next.accepted(), next.message());
        assertFalse(next.penalty());
        assertEquals(0, next.charged());
        assertEquals(left, info().balance());
    }

    // ------------------------------------------------------------------ monthly pass x route x expiry day

    static Stream<Arguments> passCases() {
        return Stream.of(Category.values()).flatMap(c -> Stream.of(
                Arguments.of(c, PassType.SINGLE_ROUTE, 1, 1), Arguments.of(c, PassType.SINGLE_ROUTE, 86, 86),
                Arguments.of(c, PassType.INTERLINE, 0, 1), Arguments.of(c, PassType.INTERLINE, 0, 86)));
    }

    @ParameterizedTest(name = "{0} {1} pass {2}, rides {3}")
    @MethodSource("passCases")
    void validPassRecordsTheRideWithoutChargingUntilItsLastDayInclusive(Category c, PassType type, int passRoute,
                                                                       int rideRoute) {
        BusCardClient card = card(c, 500_000);
        var plan = app.kiosk.planPass(card, type, type == PassType.INTERLINE ? null : passRoute, TODAY);
        app.kiosk.buyPass(card, plan, false, PIN, AT);
        LocalDate last = plan.newExpiry();
        long balance = info().balance();
        boolean flat = route(rideRoute).mode() == com.buscard.common.CardConstants.RouteMode.FLAT;

        LocalDateTime lastDay = last.atTime(10, 0);
        TapResult free = in(card, rideRoute, 0, lastDay);
        assertTrue(free.accepted(), free.message());
        assertTrue(free.passUsed());
        assertEquals(0, free.charged());
        long counter = info().txCounter();
        assertEquals(3, counter, "the ride is still written on the chip");
        if (!flat) {
            TapResult alight = out(card, rideRoute, 3, lastDay.plusMinutes(20));
            assertTrue(alight.accepted(), alight.message());
            assertTrue(alight.passUsed());
            assertEquals(0, alight.charged());
        }
        assertEquals(balance, info().balance());
        assertNull(free.walletCardId());

        LocalDateTime dayAfter = last.plusDays(1).atTime(10, 0);
        TapResult paid = in(card, rideRoute, 0, dayAfter);
        assertTrue(paid.accepted(), paid.message());
        assertFalse(paid.passUsed());
        if (flat) {
            assertEquals(disc(rideRoute == 1 ? 7_000 : 8_000, c), paid.charged());
        } else {
            TapResult alight = out(card, rideRoute, 3, dayAfter.plusMinutes(20));
            assertEquals(disc(12_500, c), alight.charged());
        }
        assertLedger("C1", info());
    }

    @ParameterizedTest
    @EnumSource(Category.class)
    void passForAnotherRouteIsRefusedOnItsLastDayAndWalletPaysOnlyOnChoice(Category c) {
        BusCardClient card = card(c, 500_000);
        var plan = app.kiosk.planPass(card, PassType.SINGLE_ROUTE, 32, TODAY);
        app.kiosk.buyPass(card, plan, false, PIN, AT);
        LocalDateTime lastDay = plan.newExpiry().atTime(10, 0);
        for (int other : new int[] {1, 86, 99}) {
            CardInfo before = info();
            TapResult r = in(card, other, 0, lastDay);
            assertRefused(r, before, info());
            assertEquals("Vé tháng không áp dụng cho tuyến này", r.message());
            assertEquals("C1", r.walletCardId());
        }
        TapResult wallet = app.terminal.tapInWithWallet(card, "C1", route(1), station(1, 0), lastDay);
        assertTrue(wallet.accepted(), wallet.message());
        assertEquals(disc(7_000, c), wallet.charged());
        assertFalse(wallet.passUsed());
        TapResult own = in(card, 32, 0, lastDay.plusMinutes(30));
        assertTrue(own.accepted());
        assertEquals(0, own.charged());
    }

    // ------------------------------------------------------------------ card expiry and low balance

    @Test
    void cardExpiringTodayStillRidesTodayButNotTomorrow() {
        long p = server.addPassenger("Hết hạn hôm nay", Category.NORMAL, null);
        BusCardClient card = blank("exp");
        app.admin.issue(card, "EXP1", TODAY, p, PIN);
        app.kiosk.topUp(card, "50000", PIN, AT);
        TapResult today = in(card, 1, 0, AT.plusHours(1));
        assertTrue(today.accepted(), today.message());
        CardInfo before = info();
        TapResult tomorrow = in(card, 1, 0, TODAY.plusDays(1).atTime(7, 0));
        assertRefused(tomorrow, before, info());
        assertTrue(tomorrow.message().toLowerCase().contains("hết hạn"), tomorrow.message());
    }

    @Test
    void lowBalanceWarningIsBelowTwentyThousandOnEveryPath() {
        BusCardClient edge = card(Category.NORMAL, 27_000);
        TapResult at20k = in(edge, 1, 0, AT);
        assertEquals(20_000, at20k.balance().longValue());
        assertFalse(at20k.lowBalance(), "exactly 20.000 is not low");
        assertFalse(KioskService.isLow(info()));

        BusCardClient below = card(Category.NORMAL, 26_999);
        TapResult at19999 = in(below, 1, 0, AT);
        assertEquals(19_999, at19999.balance().longValue());
        assertTrue(at19999.lowBalance());
        assertTrue(KioskService.isLow(info()));

        BusCardClient distance = card(Category.NORMAL, 32_500);
        in(distance, 86, 0, AT);
        TapResult alight = out(distance, 86, 3, AT.plusMinutes(20));
        assertEquals(20_000, alight.balance().longValue());
        assertFalse(alight.lowBalance());

        // Kiosk top-up result
        BusCardClient kiosk = card(Category.NORMAL, 0);
        assertTrue(app.kiosk.topUp(kiosk, "19999", PIN, AT).lowBalance());
    }

    @Test
    void kioskTopUpOfOneDongMoreReachesTheLimitAndIsNotLow() {
        BusCardClient kiosk = card(Category.NORMAL, 0);
        assertTrue(app.kiosk.topUp(kiosk, "19999", PIN, AT).lowBalance());
        assertFalse(app.kiosk.topUp(kiosk, "1001", PIN, AT.plusMinutes(1)).lowBalance());
        assertEquals(21_000, info().balance());
    }

    // ------------------------------------------------------------------ every refusal shows the balance

    @Test
    void everyKindOfRefusalShowsTheChipBalanceAndChangesNothing() {
        BusCardClient c = card(Category.NORMAL, 12_345);
        refuse(c, () -> out(c, 1, 0, AT), "FLAT tap-out");
        refuse(c, () -> out(c, 86, 2, AT), "not on board");
        assertTrue(in(c, 99, 0, AT).accepted());
        refuse(c, () -> out(c, 86, 2, AT.plusMinutes(5)), "tap-out on another route");
        refuse(c, () -> in(c, 1, 0, TODAY.plusYears(6).atTime(8, 0)), "expired card");

        server.cards.get("C1").adminStatus = "LOCKED";
        refuse(c, () -> in(c, 1, 0, AT.plusMinutes(6)), "locked by admin");
        server.cards.get("C1").adminStatus = "LOST";
        refuse(c, () -> in(c, 1, 0, AT.plusMinutes(6)), "reported lost");
        server.cards.get("C1").adminStatus = "NORMAL";

        server.setDown(true);
        BusCardClient stranger = blank("stranger");
        stranger.personalize("ZZ9", EXPIRY, Category.NORMAL, (RSAPublicKey) server.issuerKeys.getPublic(), PIN);
        stranger.activate(IssuerAuthority.withKey(server.issuerKeys.getPrivate()));
        stranger.verifyPin(PIN);
        stranger.topUp(IssuerAuthority.withKey(server.issuerKeys.getPrivate()), 54_321, AT); // enough to ride
        refuse(stranger, () -> in(stranger, 1, 0, AT), "unknown card offline");
        server.setDown(false);
        refuse(stranger, () -> in(stranger, 1, 0, AT), "unknown card online");

        BusCardClient pinLocked = card(Category.NORMAL, 30_000);
        for (int i = 0; i < 5; i++) {
            try {
                app.kiosk.verifyPin(pinLocked, "0000");
            } catch (RuntimeException expected) {
                // counted
            }
        }
        assertEquals(CardState.LOCKED, info().state());
        refuse(pinLocked, () -> in(pinLocked, 1, 0, AT), "PIN-locked card");

        BusCardClient black = card(Category.NORMAL, 30_000);
        server.block(info().cardId(), "gian lận", "MANUAL");
        refuse(black, () -> in(black, 1, 0, AT), "blacklisted");
    }

    private void refuse(BusCardClient c, Supplier<TapResult> tap, String what) {
        CardInfo before = c.getInfo();
        TapResult r = tap.get();
        CardInfo after = c.getInfo();
        assertFalse(r.accepted(), what);
        assertEquals(before.balance(), r.balance() == null ? -1 : r.balance().longValue(), what + ": " + r.message());
        assertFalse(r.message() == null || r.message().isBlank(), what);
        assertEquals(before.balance(), after.balance(), what);
        assertEquals(before.txCounter(), after.txCounter(), what);
    }
}
