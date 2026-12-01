package com.buscard.desktop.service;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.buscard.common.BusCardClient;
import com.buscard.common.CardConstants.CardState;
import com.buscard.common.CardConstants.Category;
import com.buscard.common.CardConstants.LockReason;
import com.buscard.common.CardConstants.PassType;
import com.buscard.common.CardStatusException;
import com.buscard.desktop.net.Api.Card;
import com.buscard.desktop.net.BackendException;
import com.buscard.desktop.service.AdminService.IssueResult;
import com.buscard.desktop.support.DesktopTest;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class AdminServiceTest extends DesktopTest {

    private static final byte[] PHOTO = {10, 20, 30, 40};
    private static final String NEW_PIN = "2468";

    @Test
    void registersPassengerAndIssuesCard() {
        long id = app.admin.savePassenger(null, Inputs.profile("Trần Bình", "2001-02-03", "0911222333",
                Category.STUDENT), PHOTO).id();
        BusCardClient card = blank("slot_1");
        IssueResult r = app.admin.issue(card, "BC01", EXPIRY, id, PIN);
        assertEquals("ACTIVE", r.card().status());
        assertEquals(CardState.ACTIVE, info().state());
        assertEquals(Category.STUDENT, info().category());
        assertEquals(id, server.cards.get("BC01").passengerId);
        card.verifyPin(PIN);
        assertEquals("Trần Bình", card.readProfile().fullName());
        assertArrayEquals(PHOTO, card.readPhoto(info().photoLength()));
        assertNull(app.cache.draft("BC01"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"POST /api/cards", "POST /api/issuer/sign", "PUT /api/cards/BC01/sync",
            "GET /api/passengers/1/photo"})
    void interruptedIssueIsResumable(String failingCall) {
        long passenger = server.addPassenger("Trần Bình", Category.NORMAL, PHOTO);
        BusCardClient card = blank("slot_1");
        server.failNext(failingCall, 500);
        assertThrows(BackendException.class, () -> app.admin.issue(card, "BC01", EXPIRY, passenger, PIN));
        assertFalse(info().state() == CardState.INSTALLED, "the chip was already personalized");
        assertNotNull(app.admin.draftFor(info()));

        // Later: the card is put back in and the issuance continues.
        app.slots.eject();
        app.slots.insertSavedSimulatedCard("slot_1");
        BusCardClient again = app.slots.getClient();
        IssueResult r = app.admin.resume(again, PIN, NOW);
        assertEquals("ACTIVE", r.card().status());
        assertEquals(CardState.ACTIVE, info().state());
        assertEquals(passenger, server.cards.get("BC01").passengerId);
        again.verifyPin(PIN);
        assertEquals("Trần Bình", again.readProfile().fullName());
        assertArrayEquals(PHOTO, again.readPhoto(info().photoLength()));
        assertNull(app.cache.draft("BC01"));
        assertEquals(1, server.cards.size());
    }

    @Test
    void chipStaysBlankWhenTheBackendIsUnreachableOrTheIdIsTaken() {
        long passenger = server.addPassenger("Trần Bình", Category.NORMAL, null);
        issued("BC01", Category.NORMAL, 0);
        BusCardClient card = blank("slot_2");
        assertThrows(ServiceException.class, () -> app.admin.issue(card, "BC01", EXPIRY, passenger, PIN));
        assertThrows(ServiceException.class, () -> app.admin.issue(card, "mã có dấu", EXPIRY, passenger, PIN));
        assertEquals(CardState.INSTALLED, info().state());
        server.setDown(true);
        assertThrows(BackendException.class, () -> app.admin.issue(card, "BC02", EXPIRY, passenger, PIN));
        assertEquals(CardState.INSTALLED, info().state());
    }

    // ------------------------------------------------------------------ linking a passenger

    @Test
    void passengerIsLinkedToACardThatHasNone() {
        BusCardClient card = issued("BC01", Category.STUDENT, 0);
        server.cards.get("BC01").passengerId = null;
        long normal = server.addPassenger("Sai đối tượng", Category.NORMAL, null);
        long student = server.addPassenger("Đúng đối tượng", Category.STUDENT, PHOTO);
        assertThrows(ServiceException.class, () -> app.admin.linkPassenger("BC01", normal));
        assertThrows(ServiceException.class, () -> app.admin.linkPassenger("NOPE", student));
        assertNull(server.cards.get("BC01").passengerId);

        assertEquals(student, app.admin.linkPassenger("BC01", student).passengerId());
        assertThrows(ServiceException.class, () -> app.admin.linkPassenger("BC01", student), "already linked");
        // Functions that need the record work now.
        app.admin.resetPin(card, NEW_PIN);
        card.verifyPin(NEW_PIN);
        assertEquals("Đúng đối tượng", card.readProfile().fullName());
        login("kiosk");
        assertEquals(403, assertThrows(com.buscard.desktop.net.BackendRejectedException.class,
                () -> app.backend.linkPassenger("BC01", student)).status());
    }

    // ------------------------------------------------------------------ life cycle

    @Test
    void lostCardIsReportedWithoutTheCard() {
        issued("BC01", Category.NORMAL, 50_000);
        app.slots.eject();
        Card lost = app.admin.reportLost("BC01", "Khách báo mất");
        assertEquals("LOST", lost.status());
        assertTrue(app.blacklist.contains("BC01"), "known to this machine at once, even offline");

        app.slots.insertSavedSimulatedCard("BC01");
        server.setDown(true);
        assertFalse(app.terminal.tapIn(app.slots.getClient(), route(1), station(1, 0), NOW).accepted());
        server.setDown(false);
        app.admin.cancelLost("BC01", "Tìm thấy");
        assertTrue(app.terminal.tapIn(app.slots.getClient(), route(1), station(1, 0), NOW).accepted());
    }

    @Test
    void lockAndRevokeReachTheChip() {
        BusCardClient card = issued("BC01", Category.NORMAL, 0);
        assertThrows(ServiceException.class, () -> app.admin.lock("BC01", "  "));
        app.admin.lock("BC01", "kiểm tra");
        app.admin.applyStatusToChip(card);
        assertEquals(CardState.LOCKED, info().state());
        app.admin.unlock("BC01", "xong");
        app.admin.applyStatusToChip(card);
        assertEquals(CardState.ACTIVE, info().state());
        app.admin.revoke("BC01", "thu hồi");
        app.admin.applyStatusToChip(card);
        assertEquals(CardState.REVOKED, info().state());
        assertEquals("REVOKED", server.cards.get("BC01").state);
    }

    @Test
    void syncNeverSendsBalanceCounterOrPass() {
        issued("BC01", Category.NORMAL, 50_000);
        assertFalse(server.syncBodies.isEmpty());
        server.syncBodies.forEach(b -> {
            List<String> names = new java.util.ArrayList<>();
            b.fieldNames().forEachRemaining(names::add);
            assertEquals(List.of("state", "lockReason", "category", "cardExpiry"), names);
        });
    }

    @Test
    void renewAndCategoryChange() {
        BusCardClient card = issued("BC01", Category.NORMAL, 0);
        assertEquals(TODAY.plusYears(7), app.admin.renew(card, "7"));
        assertEquals(TODAY.plusYears(7), server.cards.get("BC01").cardExpiry);
        app.admin.changeCategory(card, Category.ELDERLY);
        assertEquals(Category.ELDERLY, info().category());
        assertEquals("ELDERLY", server.cards.get("BC01").category);
        assertEquals("ELDERLY", server.passengers.get(server.cards.get("BC01").passengerId).get("category"));
    }

    @Test
    void cloneCannotBeServiced() {
        issued("BC01", Category.NORMAL, 0);
        BusCardClient clone = blank("clone");
        clone.personalize("BC01", EXPIRY, Category.NORMAL,
                (java.security.interfaces.RSAPublicKey) server.issuerKeys.getPublic(), PIN);
        assertThrows(ServiceException.class, () -> app.admin.resetPin(clone, NEW_PIN));
        assertThrows(ServiceException.class, () -> app.admin.renew(clone, "3"));
        assertThrows(ServiceException.class, () -> app.admin.resume(clone, PIN, NOW));
    }

    // ------------------------------------------------------------------ PIN reset

    @Test
    void resetPinRewritesProfileAndPhotoFromTheBackend() {
        BusCardClient card = issued("BC01", Category.STUDENT, 0, PHOTO);
        for (int i = 0; i < 5; i++) {
            assertThrows(CardStatusException.class, () -> app.kiosk.verifyPin(card, "0000"));
        }
        assertEquals(LockReason.PIN, info().lockReason());
        app.admin.resetPin(card, NEW_PIN);
        assertEquals(CardState.ACTIVE, info().state());
        assertEquals("ACTIVE", server.cards.get("BC01").state);
        card.select();
        card.verifyPin(NEW_PIN);
        assertEquals("Hành khách BC01", card.readProfile().fullName());
        assertArrayEquals(PHOTO, card.readPhoto(info().photoLength()));
    }

    @Test
    void resetPinDoesNotWipeWhenTheRecordCannotBeRead() {
        BusCardClient card = issued("BC01", Category.STUDENT, 0, PHOTO);
        server.failNext("GET /api/passengers/", 500);
        assertThrows(BackendException.class, () -> app.admin.resetPin(card, NEW_PIN));
        card.verifyPin(PIN);
        assertNotNull(card.readProfile());
    }

    // ------------------------------------------------------------------ reissue

    private BusCardClient oldCardWithPass() {
        BusCardClient old = issued("BC01", Category.NORMAL, 500_000, PHOTO);
        app.kiosk.buyPass(old, app.kiosk.planPass(old, PassType.SINGLE_ROUTE, 32, TODAY), false, PIN, NOW);
        return old; // 340.000 left, pass on route 32
    }

    private void assertTransferred(BusCardClient card) {
        assertEquals("BC02", info().cardId());
        assertEquals(CardState.ACTIVE, info().state());
        assertEquals(340_000, info().balance());
        assertEquals(PassType.SINGLE_ROUTE, info().passType());
        assertEquals(32, info().passRoute());
        assertEquals(TODAY.plusDays(30), info().passExpiry());
        assertEquals(2, info().txCounter(), "one transfer and one pass, never repeated");
        FakeState s = new FakeState();
        assertEquals(340_000, s.newBalance);
        assertEquals(0, s.pending);
        assertNull(server.cards.get("BC02").transferPass);
        assertEquals("REPLACED", server.cards.get("BC01").adminStatus);
        card.verifyPin(NEW_PIN);
        assertEquals("Hành khách BC01", card.readProfile().fullName());
        assertNull(app.cache.draft("BC02"));
    }

    private final class FakeState {
        final long newBalance = server.cards.get("BC02").balance;
        final long pending = server.cards.get("BC02").pendingTransfer;
    }

    @Test
    void reissueMovesBalanceAndPass() {
        oldCardWithPass();
        BusCardClient fresh = blank("slot_2");
        app.admin.reissue(fresh, "BC01", "BC02", EXPIRY, "Thẻ hỏng", NEW_PIN, NOW);
        assertTransferred(fresh);
        assertTrue(server.signRequests.stream().anyMatch(n -> "TRANSFER".equals(n.path("purpose").asText())
                && n.path("cardId").asText().equals("BC02")));
        // Running it again changes nothing.
        app.admin.resume(fresh, NEW_PIN, NOW);
        assertTransferred(fresh);
    }

    @ParameterizedTest
    @ValueSource(strings = {"POST /api/cards/BC01/reissue", "POST /api/issuer/sign", "PUT /api/cards/BC02/sync",
            "GET /api/passengers/1/photo", "POST /api/transactions"})
    void interruptedReissueResumesFromTheNewCard(String failingCall) {
        oldCardWithPass();
        BusCardClient fresh = blank("slot_2");
        server.failNext(failingCall, 500);
        assertThrows(RuntimeException.class,
                () -> app.admin.reissue(fresh, "BC01", "BC02", EXPIRY, "Thẻ hỏng", NEW_PIN, NOW));
        app.slots.eject();
        app.slots.insertSavedSimulatedCard("slot_2");
        app.admin.resume(app.slots.getClient(), NEW_PIN, NOW);
        assertTransferred(app.slots.getClient());
    }

    @Test
    void transferIsNotRepeatedWhileItsRecordIsMissing() {
        oldCardWithPass();
        BusCardClient fresh = blank("slot_2");
        server.failNext("POST /api/transactions", 403); // transfer executed on the chip, record refused
        assertThrows(ServiceException.class,
                () -> app.admin.reissue(fresh, "BC01", "BC02", EXPIRY, "Thẻ hỏng", NEW_PIN, NOW));
        assertEquals(340_000, info().balance());
        ServiceException e = assertThrows(ServiceException.class, () -> app.admin.resume(fresh, NEW_PIN, NOW));
        assertTrue(e.getMessage().contains("chưa đối soát"), e.getMessage());
        assertEquals(340_000, info().balance(), "must not be topped up twice");
        app.queue.retry(app.queue.rejected().get(0));
        app.admin.resume(fresh, NEW_PIN, NOW);
        assertTransferred(fresh);
    }

    @Test
    void reissueOfAFraudCardStopsBeforeTheNewChipIsPersonalized() {
        oldCardWithPass();
        server.block("BC01", "Lệch số dư", "FRAUD");
        BusCardClient fresh = blank("slot_2");
        assertThrows(ServiceException.class,
                () -> app.admin.reissue(fresh, "BC01", "BC02", EXPIRY, "x", NEW_PIN, NOW));
        assertEquals(CardState.INSTALLED, info().state());
    }

    @Test
    void reissueRefusesRevokedOrAlreadyReplacedCards() {
        issued("BC01", Category.NORMAL, 0);
        app.admin.revoke("BC01", "x");
        BusCardClient fresh = blank("slot_2");
        assertThrows(ServiceException.class,
                () -> app.admin.reissue(fresh, "BC01", "BC02", EXPIRY, "x", NEW_PIN, NOW));
        assertEquals(CardState.INSTALLED, info().state());
    }
}
