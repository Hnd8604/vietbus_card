package com.buscard.desktop.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.buscard.common.BusCardClient;
import com.buscard.common.CardConstants.CardState;
import com.buscard.common.CardConstants.Category;
import com.buscard.common.CardConstants.PassType;
import com.buscard.common.IssuerAuthority;
import com.buscard.desktop.service.TerminalService.TapResult;
import com.buscard.desktop.service.TransactionService.Status;
import com.buscard.desktop.support.DesktopTest;
import java.security.interfaces.RSAPublicKey;
import org.junit.jupiter.api.Test;

class TerminalServiceTest extends DesktopTest {

    private TapResult in(BusCardClient card, int route, int station) {
        return app.terminal.tapIn(card, route(route), station(route, station), NOW);
    }

    private TapResult byWallet(BusCardClient card, String cardId, int route) {
        return app.terminal.tapInWithWallet(card, cardId, route(route), station(route, 0), NOW);
    }

    /** Card with a pass on route 32 only. */
    private BusCardClient withPass32(String cardId, long balance) {
        BusCardClient card = issued(cardId, Category.NORMAL, balance);
        app.kiosk.buyPass(card, app.kiosk.planPass(card, PassType.SINGLE_ROUTE, 32, TODAY), false, PIN, NOW);
        return card;
    }

    private TapResult out(BusCardClient card, int route, int station) {
        return app.terminal.tapOut(card, route(route), station(route, station), NOW.plusMinutes(30));
    }

    /** A chip with the same id but its own key, issued outside the system. */
    private BusCardClient clone(String cardId) {
        BusCardClient c = blank("clone_" + cardId);
        c.personalize(cardId, EXPIRY, Category.NORMAL, (RSAPublicKey) server.issuerKeys.getPublic(), PIN);
        c.activate(IssuerAuthority.withKey(server.issuerKeys.getPrivate()));
        c.verifyPin(PIN);
        c.topUp(IssuerAuthority.withKey(server.issuerKeys.getPrivate()), 50_000, NOW);
        return c;
    }

    @Test
    void flatAndDistanceFaresWithDiscount() {
        BusCardClient card = issued("BC01", Category.STUDENT, 100_000);
        login("terminal");
        TapResult flat = in(card, 1, 0);
        assertTrue(flat.accepted());
        assertEquals(3_500, flat.charged());
        assertEquals(96_500, flat.balance());
        assertTrue(in(card, 86, 0).accepted());
        TapResult closed = out(card, 86, 3);
        assertEquals((5_000 + 3 * 2_500) / 2, closed.charged());
        assertEquals(Status.ACCEPTED, closed.outcome().status());
    }

    @Test
    void penaltyFollowsThePreviousRouteWithDiscount() {
        BusCardClient student = issued("BC01", Category.STUDENT, 100_000);
        assertTrue(in(student, 86, 0).accepted());
        TapResult next = in(student, 1, 0); // route 1: max fare 7.000; open trip on 86: max 20.000
        assertTrue(next.penalty());
        assertEquals(10_000 + 3_500, next.charged());

        BusCardClient elderly = issued("BC02", Category.ELDERLY, 100_000);
        in(elderly, 86, 0);
        assertEquals(0, in(elderly, 1, 0).charged());

        BusCardClient normal = issued("BC03", Category.NORMAL, 100_000);
        in(normal, 86, 0);
        assertEquals(27_000, in(normal, 1, 0).charged());
    }

    @Test
    void unknownCardIsRefusedOnlineAndOffline() {
        BusCardClient stranger = clone("BC99");
        TapResult online = in(stranger, 1, 0);
        assertFalse(online.accepted());
        assertTrue(online.alert());
        assertEquals(50_000, online.balance());
        server.setDown(true);
        TapResult offline = in(stranger, 1, 0);
        assertFalse(offline.accepted(), "must not trust the key the card itself presents");
        assertEquals(50_000, offline.balance());
        assertEquals(50_000, info().balance());
        assertEquals(0, app.queue.size());
    }

    @Test
    void knownCardWorksOfflineAndIsQueued() {
        BusCardClient card = issued("BC01", Category.NORMAL, 100_000);
        login("terminal");
        server.setDown(true);
        TapResult tap = in(card, 1, 0);
        assertTrue(tap.accepted());
        assertFalse(tap.online());
        assertEquals(Status.QUEUED, tap.outcome().status());
        server.setDown(false);
        app.sync.runOnce();
        assertTrue(server.accepted.containsKey("BC01#2"));
    }

    @Test
    void cloneOfAKnownCardIsRefusedOfflineOnBothTaps() {
        issued("BC01", Category.NORMAL, 100_000);
        BusCardClient clone = clone("BC01");
        server.setDown(true);
        TapResult tap = in(clone, 1, 0);
        assertFalse(tap.accepted());
        assertEquals(50_000, info().balance());
    }

    @Test
    void tapOutAuthenticatesTheCard() {
        issued("BC01", Category.NORMAL, 100_000);
        BusCardClient clone = clone("BC01");
        clone.tapIn(86, 8601, NOW, 5_000, 0, com.buscard.common.CardConstants.RouteMode.DISTANCE);
        TapResult tap = out(clone, 86, 3);
        assertFalse(tap.accepted());
        assertTrue(tap.alert());
        assertTrue(tap.message().contains("giả mạo"));
        assertEquals(50_000, tap.balance());
        assertTrue(info().onBoard());
    }

    @Test
    void tapOutChecksTheBlacklist() {
        BusCardClient card = issued("BC01", Category.NORMAL, 100_000);
        in(card, 86, 0);
        server.block("BC01", "gian lận", "MANUAL");
        TapResult tap = out(card, 86, 3);
        assertFalse(tap.accepted());
        assertTrue(tap.message().contains("danh sách đen"));
        assertEquals(100_000, tap.balance());
    }

    @Test
    void blacklistIsCachedAndUsedOffline() {
        BusCardClient card = issued("BC01", Category.NORMAL, 100_000);
        server.block("BC01", "gian lận", "MANUAL");
        app.sync.runOnce();
        server.setDown(true);
        TapResult tap = in(card, 1, 0);
        assertFalse(tap.accepted());
        assertTrue(tap.message().contains("danh sách đen"));
        server.setDown(false);
        server.blacklist.clear();
        app.sync.runOnce();
        server.setDown(true);
        assertTrue(in(card, 1, 0).accepted(), "removed entries are released");
    }

    @Test
    void offlineWithoutAnyBlacklistRefuses() {
        BusCardClient card = issued("BC01", Category.NORMAL, 100_000);
        dir.resolve("blacklist_cache.json").toFile().delete();
        server.setDown(true);
        assertFalse(in(card, 1, 0).accepted());
    }

    @Test
    void blacklistedCardIsLockedByAnOnlineTerminal() {
        BusCardClient card = issued("BC01", Category.NORMAL, 100_000);
        server.block("BC01", "gian lận", "MANUAL");
        login("terminal");
        TapResult tap = in(card, 1, 0);
        assertFalse(tap.accepted());
        assertTrue(tap.alert());
        assertEquals(100_000, tap.balance());
        assertEquals(CardState.LOCKED, info().state());
        TapResult again = in(card, 1, 0);
        assertTrue(again.message().contains("Bị khóa"));
        assertEquals(100_000, again.balance());
    }

    @Test
    void administrativeStatusStopsTheCardOnlineAndOffline() {
        BusCardClient card = issued("BC01", Category.NORMAL, 100_000);
        server.cards.get("BC01").adminStatus = "LOCKED";
        TapResult tap = in(card, 1, 0);
        assertFalse(tap.accepted());
        assertTrue(tap.message().contains("Bị khóa"));
        server.setDown(true);
        assertFalse(in(card, 1, 0).accepted());
    }

    @Test
    void everyDenialShowsTheBalance() {
        BusCardClient card = issued("BC01", Category.NORMAL, 5_000);
        TapResult funds = in(card, 1, 0);
        assertEquals("Số dư không đủ", funds.message());
        assertEquals(5_000, funds.balance());
        assertTrue(funds.lowBalance());

        TapResult notOnBoard = out(card, 86, 0);
        assertFalse(notOnBoard.accepted());
        assertEquals(5_000, notOnBoard.balance());

        TapResult expired = app.terminal.tapIn(card, route(1), station(1, 0), NOW.plusYears(6));
        assertTrue(expired.message().contains("hết hạn"));
        assertEquals(5_000, expired.balance());

        app.kiosk.buyPass(topped(card, 300_000), app.kiosk.planPass(card, PassType.SINGLE_ROUTE, 32, TODAY), false,
                PIN, NOW);
        long left = info().balance();
        drain(card, 7_000);
        TapResult wrongRoute = byWallet(card, "BC01", 1);
        assertEquals("Vé tháng không áp dụng cho tuyến này", wrongRoute.message());
        assertEquals(info().balance(), wrongRoute.balance());
        assertTrue(left > info().balance());
    }

    private BusCardClient topped(BusCardClient card, long amount) {
        app.kiosk.topUp(card, String.valueOf(amount), PIN, NOW);
        return card;
    }

    private void drain(BusCardClient card, long below) {
        while (card.getInfo().balance() >= below) {
            assertTrue(byWallet(card, "BC01", 1).accepted());
        }
    }

    private void copySlot(String from, String to) throws java.io.IOException {
        app.slots.eject();
        java.nio.file.Path src = dir.resolve(from);
        try (var walk = java.nio.file.Files.walk(src)) {
            for (var p : walk.toList()) {
                var target = dir.resolve(to).resolve(src.relativize(p).toString());
                if (java.nio.file.Files.isDirectory(p)) {
                    java.nio.file.Files.createDirectories(target);
                } else {
                    java.nio.file.Files.copy(p, target, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                }
            }
        }
    }

    @Test
    void offlineValidatorRefusesARolledBackImageItHasSeenAhead() throws Exception {
        issued("BC01", Category.NORMAL, 100_000);
        copySlot("BC01", "DUMP"); // counter 1
        app.slots.insertSavedSimulatedCard("BC01");
        assertTrue(in(app.slots.getClient(), 1, 0).accepted()); // delivered: the terminal knows counter 2
        server.setDown(true);
        copySlot("DUMP", "BC01");
        app.slots.insertSavedSimulatedCard("BC01");
        TapResult dump = in(app.slots.getClient(), 1, 0);
        assertFalse(dump.accepted(), dump.message());
        assertTrue(dump.alert());
        assertEquals(100_000, dump.balance());
        assertEquals(1, info().txCounter(), "nothing written on the dump");
    }

    @Test
    void offlineValidatorAcceptsACardThatWasUsedElsewhereSinceItLastSawIt() {
        BusCardClient card = issued("BC01", Category.NORMAL, 100_000);
        assertTrue(in(card, 1, 0).accepted());
        // Two rides at other validators this terminal never heard of: the counter only grew.
        card.tapIn(32, 3201, NOW, 8_000, 0, com.buscard.common.CardConstants.RouteMode.FLAT);
        card.tapIn(32, 3202, NOW, 8_000, 0, com.buscard.common.CardConstants.RouteMode.FLAT);
        server.setDown(true);
        TapResult tap = in(card, 1, 0);
        assertTrue(tap.accepted(), tap.message());
        assertFalse(tap.alert());
    }

    @Test
    void lowBalanceWarningBelowTwentyThousand() {
        BusCardClient edge = issued("BC02", Category.NORMAL, 27_000);
        assertFalse(in(edge, 1, 0).lowBalance(), "exactly 20.000 is not low");
        assertTrue(in(edge, 1, 0).lowBalance());
    }

    @Test
    void passForAnotherRouteIsRefusedBeforeAnyChipChange() {
        BusCardClient card = withPass32("BC01", 400_000);
        login("terminal");
        for (int route : new int[] {1, 86}) {
            TapResult tap = in(card, route, 0);
            assertFalse(tap.accepted());
            assertFalse(tap.alert());
            assertEquals("Vé tháng không áp dụng cho tuyến này", tap.message());
            assertEquals(240_000, tap.balance());
            assertEquals("BC01", tap.walletCardId());
        }
        assertEquals(2, info().txCounter(), "only top-up and pass purchase");
        assertFalse(info().onBoard());
        server.setDown(true);
        assertFalse(in(card, 1, 0).accepted(), "offline too");
        assertEquals(2, info().txCounter());
    }

    @Test
    void walletChoiceRunsTheFullVerificationAgain() {
        BusCardClient card = withPass32("BC01", 400_000);
        assertEquals("BC01", in(card, 1, 0).walletCardId());
        server.block("BC01", "gian lận", "MANUAL");
        TapResult blocked = byWallet(card, "BC01", 1);
        assertFalse(blocked.accepted());
        assertTrue(blocked.alert());
        assertEquals(2, info().txCounter());

        withPass32("BC02", 400_000);
        BusCardClient clone = clone("BC02");
        TapResult cloned = byWallet(clone, "BC02", 1);
        assertFalse(cloned.accepted());
        assertTrue(cloned.alert());
        assertEquals(50_000, info().balance());
    }

    @Test
    void walletChoiceIsOnlyForTheCardThatMadeIt() {
        withPass32("BC01", 400_000);
        BusCardClient other = issued("BC02", Category.NORMAL, 100_000);
        TapResult tap = byWallet(other, "BC01", 1);
        assertFalse(tap.accepted());
        assertEquals(100_000, info().balance());
    }

    @Test
    void expiredPassAndInterlinePassAreNotAffected() {
        BusCardClient expired = withPass32("BC01", 400_000);
        TapResult later = app.terminal.tapIn(expired, route(1), station(1, 0), NOW.plusDays(31));
        assertTrue(later.accepted());
        assertEquals(7_000, later.charged());

        BusCardClient interline = issued("BC02", Category.NORMAL, 400_000);
        app.kiosk.buyPass(interline, app.kiosk.planPass(interline, PassType.INTERLINE, null, TODAY), false, PIN, NOW);
        TapResult free = in(interline, 1, 0);
        assertTrue(free.accepted());
        assertEquals(0, free.charged());
        assertEquals(null, free.walletCardId());
    }

    @Test
    void openTripOnAnotherRouteCanStillBeClosed() {
        BusCardClient card = issued("BC01", Category.NORMAL, 400_000);
        assertTrue(in(card, 86, 0).accepted());
        app.kiosk.buyPass(card, app.kiosk.planPass(card, PassType.SINGLE_ROUTE, 32, TODAY), false, PIN, NOW);
        TapResult closed = out(card, 86, 1);
        assertTrue(closed.accepted());
        assertEquals(7_500, closed.charged());
    }

    @Test
    void monthlyPassCoversItsRouteAndWalletPaysOthersOnChoice() {
        BusCardClient card = withPass32("BC01", 400_000);
        TapResult covered = in(card, 32, 0);
        assertTrue(covered.passUsed());
        assertEquals(0, covered.charged());
        TapResult other = byWallet(card, "BC01", 1);
        assertTrue(other.accepted());
        assertFalse(other.passUsed());
        assertEquals(7_000, other.charged());
        assertTrue(other.notes().stream().anyMatch(n -> n.contains("Vé tháng chỉ dùng cho tuyến 32")));
    }

    @Test
    void rejectedTapStillTellsTheChipWasCharged() {
        BusCardClient card = issued("BC01", Category.NORMAL, 100_000);
        server.failNext("POST /api/transactions", 409);
        TapResult tap = in(card, 1, 0);
        assertTrue(tap.accepted());
        assertEquals(93_000, tap.balance());
        assertTrue(tap.notes().stream().anyMatch(n -> n.contains("Thẻ ĐÃ ghi nhận giao dịch")));
    }
}
