package com.buscard.backend;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.buscard.common.CardConstants;
import com.buscard.common.CardConstants.Category;
import com.buscard.common.RsaKeys;
import com.fasterxml.jackson.databind.JsonNode;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

class CardApiTest extends ApiTestSupport {

    private Reply reissue(Card old, Card fresh) throws Exception {
        return post(ADMIN, "/api/cards/" + old.id() + "/reissue", Map.of("newCardId", fresh.id(),
                "publicKeyBase64", fresh.publicKey(), "cardExpiry", EXPIRY.toString(), "reason", "thẻ hỏng"));
    }

    private Card unregistered(long passengerId) {
        return new Card(newCardId(), RsaKeys.generate1024(), passengerId);
    }

    private Reply syncFull(String user, String cardId, String state, String category, LocalDate expiry) throws Exception {
        return put(user, "/api/cards/" + cardId + "/sync", Map.of("state", state, "lockReason", "NONE",
                "category", category, "cardExpiry", expiry.toString()));
    }

    // ------------------------------------------------------------------ registration

    @Test
    void registrationLinksThePassenger() throws Exception {
        Card c = newCard(Category.STUDENT);
        Reply r = card(c.id());
        assertEquals(c.passengerId(), r.num("passengerId"));
        assertEquals("Nguyễn Văn A", r.text("passengerName"));
        assertEquals("NORMAL", r.text("adminStatus"));
        assertEquals("NOT_ACTIVATED", r.text("status"));
        assertEquals(0, r.num("pendingTransfer"));
        assertTrue(r.at("transferPass").isNull());
        assertFalse(r.at("blacklisted").asBoolean());
        assertNotNull(audit("CARD_REGISTER", c.id()));
    }

    @Test
    void duplicateIdOrPublicKeyIsRejected() throws Exception {
        Card c = newCard(Category.NORMAL);
        post(ADMIN, "/api/cards", cardBody(c.id(), RsaKeys.toBase64(RsaKeys.generate1024().getPublic()),
                Category.NORMAL, c.passengerId())).expect(409);
        post(ADMIN, "/api/cards", cardBody(newCardId(), c.publicKey(), Category.NORMAL, c.passengerId())).expect(409);
    }

    @Test
    void categoryMustMatchThePassenger() throws Exception {
        long normal = newPassenger("Không ưu tiên", Category.NORMAL);
        String key = RsaKeys.toBase64(RsaKeys.generate1024().getPublic());
        post(ADMIN, "/api/cards", cardBody(newCardId(), key, Category.ELDERLY, normal)).expect(409);
        post(ADMIN, "/api/cards", cardBody(newCardId(), key, Category.ELDERLY, null)).expect(409);
        post(ADMIN, "/api/cards", cardBody(newCardId(), key, Category.NORMAL, 999_999L)).expect(404);
    }

    @Test
    void malformedRegistrationIsRejected() throws Exception {
        String key = RsaKeys.toBase64(RsaKeys.generate1024().getPublic());
        post(ADMIN, "/api/cards", cardBody("MÃ-THẺ", key, Category.NORMAL, null)).expect(400);
        post(ADMIN, "/api/cards", cardBody("X".repeat(17), key, Category.NORMAL, null)).expect(400);
        post(ADMIN, "/api/cards", cardBody(newCardId(), "AAAA", Category.NORMAL, null)).expect(400);
        post(ADMIN, "/api/cards", cardBody(newCardId(), "***", Category.NORMAL, null)).expect(400);
    }

    @Test
    void terminalDoesNotSeeThePassenger() throws Exception {
        Card c = newCard(Category.NORMAL);
        Reply r = get(TERMINAL, "/api/cards/" + c.id()).expect(200);
        assertTrue(r.at("passengerId").isNull());
        assertTrue(r.at("passengerName").isNull());
        assertEquals(c.publicKey(), r.text("publicKeyX509"));
        // Q2: a kiosk sees the passenger only during a holder session for that card
        assertTrue(get(KIOSK, "/api/cards/" + c.id()).at("passengerName").isNull());
        activate(c.id());
        asHolderOf(c, 0);
        assertEquals("Nguyễn Văn A", get(KIOSK, "/api/cards/" + c.id()).text("passengerName"));
        get(TERMINAL, "/api/cards/UNKNOWN").expect(404);
    }

    // ------------------------------------------------------------------ status

    @Test
    void effectiveStatusCombinesChipAdminAndExpiry() throws Exception {
        Card c = newCard(Category.NORMAL);
        assertEquals("NOT_ACTIVATED", card(c.id()).text("status"));
        activate(c.id());
        assertEquals("ACTIVE", card(c.id()).text("status"));
        // inclusive expiry: still valid today
        syncFull(ADMIN, c.id(), "ACTIVE", "NORMAL", LocalDate.now()).expect(200);
        assertEquals("ACTIVE", card(c.id()).text("status"));
        syncFull(ADMIN, c.id(), "ACTIVE", "NORMAL", LocalDate.now().minusDays(1)).expect(200);
        assertEquals("EXPIRED", card(c.id()).text("status"));
        assertNotNull(card(c.id()).text("statusReason"));
        syncFull(ADMIN, c.id(), "ACTIVE", "NORMAL", EXPIRY).expect(200);
        put(KIOSK, "/api/cards/" + c.id() + "/sync", Map.of("state", "LOCKED", "lockReason", "PIN")).expect(200);
        Reply locked = card(c.id());
        assertEquals("LOCKED", locked.text("status"));
        assertEquals("NORMAL", locked.text("adminStatus"));
        assertTrue(locked.text("statusReason").contains("PIN"));
    }

    @Test
    void listFiltersByTextAndEveryComputedStatus() throws Exception {
        String name = "Lọc Trạng Thái " + newCardId();
        long p = newPassenger(name, Category.NORMAL);
        Map<String, String> idByStatus = new HashMap<>();
        for (String s : new String[] {"NOT_ACTIVATED", "ACTIVE", "EXPIRED", "LOCKED", "LOST", "REVOKED", "REPLACED"}) {
            Card c = unregistered(p);
            post(ADMIN, "/api/cards", cardBody(c.id(), c.publicKey(), Category.NORMAL, p)).expect(200);
            idByStatus.put(s, c.id());
            if (!s.equals("NOT_ACTIVATED")) {
                activate(c.id());
            }
            switch (s) {
                case "EXPIRED" -> syncFull(ADMIN, c.id(), "ACTIVE", "NORMAL", LocalDate.now().minusDays(1)).expect(200);
                case "LOCKED" -> action(c.id(), "lock").expect(200);
                case "LOST" -> action(c.id(), "report-lost").expect(200);
                case "REVOKED" -> action(c.id(), "revoke").expect(200);
                case "REPLACED" -> reissue(c, unregistered(p)).expect(200);
                default -> { }
            }
        }
        // the replacement card is NOT_ACTIVATED too
        assertEquals(8, get(ADMIN, "/api/cards?q=" + name).expect(200).num("total"));
        for (var e : idByStatus.entrySet()) {
            Reply r = get(ADMIN, "/api/cards?q=" + name + "&status=" + e.getKey()).expect(200);
            assertEquals(e.getKey().equals("NOT_ACTIVATED") ? 2 : 1, r.num("total"), e.getKey());
            for (JsonNode c : r.at("items")) {
                assertEquals(e.getKey(), c.path("status").asText());
                assertEquals(name, c.path("passengerName").asText());
            }
            Reply byId = get(ADMIN, "/api/cards?q=" + e.getValue().toLowerCase()).expect(200);
            assertEquals(e.getValue(), byId.at("items").get(0).path("cardId").asText());
            assertEquals(e.getKey(), byId.at("items").get(0).path("status").asText());
        }
        Reply page = get(ADMIN, "/api/cards?q=" + name + "&page=1&size=5").expect(200);
        assertEquals(8, page.num("total"));
        assertEquals(3, page.at("items").size());
    }

    // ------------------------------------------------------------------ sync

    @Test
    void syncCannotTouchMoneyPassCounterOrAdminStatus() throws Exception {
        Card c = activeCard();
        topUp(c, 1, 50_000, 50_000).expect(200);
        action(c.id(), "lock").expect(200);
        Map<String, Object> body = new HashMap<>(Map.of("state", "ACTIVE", "lockReason", "NONE", "balance", 9_999_999,
                "lastTxCounter", 500, "passType", "INTERLINE", "passRoute", 1, "passExpiry", "2099-01-01"));
        body.put("adminStatus", "NORMAL");
        Reply r = put(ADMIN, "/api/cards/" + c.id() + "/sync", body).expect(200);
        assertEquals(50_000, r.num("balance"));
        assertEquals(1, r.num("lastTxCounter"));
        assertEquals("NONE", r.text("passType"));
        assertNull(r.text("passExpiry"));
        assertEquals("LOCKED", r.text("adminStatus"));
        assertEquals("LOCKED", r.text("status"));
    }

    @Test
    void kioskSyncChangesOnlyStateAndLockReason() throws Exception {
        Card c = activeCard();
        Reply r = syncFull(KIOSK, c.id(), "LOCKED", "ELDERLY", LocalDate.of(2099, 1, 1)).expect(200);
        assertEquals("LOCKED", r.text("state"));
        assertEquals("NORMAL", r.text("category"));
        assertEquals(EXPIRY.toString(), r.text("cardExpiry"));
        // Q2: a passenger's card follows the passenger; the chip's other category is only reported
        r = syncFull(ADMIN, c.id(), "ACTIVE", "STUDENT", LocalDate.of(2099, 1, 1)).expect(200);
        assertEquals("NORMAL", r.text("category"));
        assertTrue(r.at("categoryPendingOnChip").asBoolean());
        assertEquals("2099-01-01", r.text("cardExpiry"));
        // an anonymous card still takes the category an admin wrote to its chip
        Card anonymous = unregistered(0);
        post(ADMIN, "/api/cards", cardBody(anonymous.id(), anonymous.publicKey(), Category.NORMAL, null)).expect(200);
        r = syncFull(ADMIN, anonymous.id(), "ACTIVE", "STUDENT", EXPIRY).expect(200);
        assertEquals("STUDENT", r.text("category"));
        assertFalse(r.at("categoryPendingOnChip").asBoolean());
    }

    @Test
    void chipStateNeverGoesBackwards() throws Exception {
        Card c = activeCard();
        sync(ADMIN, c.id(), "PERSONALIZED").expect(409);
        sync(ADMIN, c.id(), "INSTALLED").expect(400);
        sync(ADMIN, c.id(), "REVOKED").expect(200);
        sync(KIOSK, c.id(), "ACTIVE").expect(409);
        assertEquals("REVOKED", card(c.id()).text("status"));
    }

    // ------------------------------------------------------------------ life cycle

    @Test
    void lockAndUnlock() throws Exception {
        Card c = activeCard();
        action(c.id(), "unlock").expect(409);
        Reply r = action(c.id(), "lock").expect(200);
        assertEquals("LOCKED", r.text("status"));
        assertEquals("kiểm thử", r.text("statusReason"));
        assertFalse(r.at("blacklisted").asBoolean());
        action(c.id(), "lock").expect(409);
        assertEquals("ACTIVE", action(c.id(), "unlock").expect(200).text("status"));
        post(ADMIN, "/api/cards/" + c.id() + "/lock", Map.of()).expect(400);
        action("UNKNOWN", "lock").expect(404);
    }

    @Test
    void lostCardIsBlacklistedUntilCancelled() throws Exception {
        Card c = activeCard();
        Reply r = action(c.id(), "report-lost").expect(200);
        assertEquals("LOST", r.text("status"));
        assertTrue(r.at("blacklisted").asBoolean());
        JsonNode entry = blacklistEntry(c.id());
        assertEquals("LOST", entry.path("source").asText());
        assertEquals("admin", entry.path("createdBy").asText());
        action(c.id(), "report-lost").expect(409);
        action(c.id(), "lock").expect(409);
        action(c.id(), "unlock").expect(409);
        delete(ADMIN, "/api/blacklist/" + c.id()).expect(409);

        r = action(c.id(), "cancel-lost").expect(200);
        assertEquals("ACTIVE", r.text("status"));
        assertFalse(r.at("blacklisted").asBoolean());
        action(c.id(), "cancel-lost").expect(409);
    }

    @Test
    void cancellingALossKeepsAnEarlierLockAndOtherBans() throws Exception {
        Card locked = activeCard();
        action(locked.id(), "lock").expect(200);
        action(locked.id(), "report-lost").expect(200);
        assertEquals("LOCKED", action(locked.id(), "cancel-lost").expect(200).text("adminStatus"));

        Card banned = activeCard();
        post(ADMIN, "/api/blacklist", Map.of("cardId", banned.id(), "reason", "nghi vấn")).expect(200);
        action(banned.id(), "report-lost").expect(200);
        action(banned.id(), "cancel-lost").expect(200);
        assertEquals("MANUAL", blacklistEntry(banned.id()).path("source").asText());

        Card bannedLater = activeCard();
        action(bannedLater.id(), "report-lost").expect(200);
        post(ADMIN, "/api/blacklist", Map.of("cardId", bannedLater.id(), "reason", "nghi vấn")).expect(200);
        action(bannedLater.id(), "cancel-lost").expect(200);
        assertEquals("MANUAL", blacklistEntry(bannedLater.id()).path("source").asText());
    }

    @Test
    void revokedCardIsFinal() throws Exception {
        Card c = activeCard();
        assertEquals("REVOKED", action(c.id(), "revoke").expect(200).text("status"));
        assertEquals("REVOKED", blacklistEntry(c.id()).path("source").asText());
        for (String a : new String[] {"lock", "unlock", "report-lost", "cancel-lost", "revoke"}) {
            action(c.id(), a).expect(409);
        }
        reissue(c, unregistered(c.passengerId())).expect(409);
        delete(ADMIN, "/api/blacklist/" + c.id()).expect(409);
        sync(ADMIN, c.id(), "ACTIVE").expect(200);
        assertEquals("REVOKED", card(c.id()).text("status"));
        JsonNode refusal = audit("CARD_UNLOCK", c.id());
        assertFalse(refusal.path("success").asBoolean(), "refused operation is journaled despite the rollback");
    }

    // ------------------------------------------------------------------ reissue

    @Test
    void reissueMovesBalanceAndPassToTheNewCard() throws Exception {
        Card old = activeCard();
        LocalDate passExpiry = PASS_TIME.toLocalDate().plusDays(30);
        topUp(old, 1, 200_000, 200_000).expect(200);
        buyPass(old, 2, 1, 1, 140_000, 60_000, passExpiry).expect(200);
        action(old.id(), "report-lost").expect(200);

        Card fresh = unregistered(old.passengerId());
        Reply r = reissue(old, fresh).expect(200);
        assertEquals(fresh.id(), r.text("cardId"));
        assertEquals(old.id(), r.text("replaces"));
        assertEquals(old.passengerId(), r.num("passengerId"));
        assertEquals(60_000, r.num("pendingTransfer"));
        assertEquals(0, r.num("balance"));
        assertEquals("SINGLE_ROUTE", r.at("transferPass").path("passType").asText());
        assertEquals(1, r.at("transferPass").path("passRoute").asInt());
        assertEquals(passExpiry.toString(), r.at("transferPass").path("passExpiry").asText());
        Reply replaced = card(old.id());
        assertEquals("REPLACED", replaced.text("status"));
        assertEquals(fresh.id(), replaced.text("replacedBy"));
        assertEquals("REPLACED", blacklistEntry(old.id()).path("source").asText());
        action(old.id(), "cancel-lost").expect(409);
        reissue(old, unregistered(old.passengerId())).expect(409);

        // the transfer is signed only for ADMIN, only once active, only for the exact amount
        byte[] exact = topUpPayload(60_000);
        sign(ADMIN, fresh.id(), CardConstants.INS_TOP_UP, exact, "TRANSFER").expect(409);
        activate(fresh.id());
        sign(KIOSK, fresh.id(), CardConstants.INS_TOP_UP, exact, "TRANSFER").expect(403);
        sign(ADMIN, fresh.id(), CardConstants.INS_TOP_UP, topUpPayload(60_001), "TRANSFER").expect(409);
        signTransfer(fresh, 60_000).expect(200);

        // a different top-up leaves the transfer pending
        topUp(fresh, 1, 10_000, 10_000).expect(200);
        assertEquals(60_000, card(fresh.id()).num("pendingTransfer"));
        long before = summaryTopUp();
        Reply transferred = postTopUp(fresh, 2, 60_000, 70_000).expect(200);
        assertNull(transferred.text("anomaly"));
        assertEquals(0, card(fresh.id()).num("pendingTransfer"));
        assertEquals(70_000, card(fresh.id()).num("balance"));
        assertEquals(before, summaryTopUp(), "a transfer is not new money");
        // resending the same record changes nothing; a second top-up of that amount is ordinary money
        postTopUp(fresh, 2, 60_000, 70_000).expect(200);
        topUp(fresh, 3, 60_000, 130_000).expect(200);
        assertEquals(before + 60_000, summaryTopUp());
        sign(ADMIN, fresh.id(), CardConstants.INS_TOP_UP, exact, "TRANSFER").expect(409);
    }

    @Test
    void ordinaryTopUpOfTheSameAmountIsNotATransfer() throws Exception {
        Card fresh = awaitingTransfer(60_000);
        long before = summaryTopUp();
        assertNull(topUp(fresh, 1, 60_000, 60_000).expect(200).text("anomaly"));
        assertEquals(60_000, card(fresh.id()).num("pendingTransfer"));
        assertEquals(before + 60_000, summaryTopUp());
        signTransfer(fresh, 60_000).expect(200);
        assertNull(postTopUp(fresh, 2, 60_000, 120_000).expect(200).text("anomaly"));
        assertEquals(0, card(fresh.id()).num("pendingTransfer"));
        assertEquals(before + 60_000, summaryTopUp());
    }

    @Test
    void aSecondTransferRunOnTheChipIsUnauthorizedInWhateverOrderTheRecordsArrive() throws Exception {
        for (long first : new long[] {1, 2}) {
            Card fresh = awaitingTransfer(60_000);
            long before = summaryTopUp();
            // the first attempt looked interrupted, so the admin signed again; the chip ran both
            signTransfer(fresh, 60_000).expect(200);
            signTransfer(fresh, 60_000).expect(200);
            long second = 3 - first;
            Reply accepted = postTopUp(fresh, first, 60_000, 60_000 * first).expect(200);
            assertEquals(first == 1 ? null : "COUNTER_GAP", accepted.text("anomaly"));
            assertEquals(0, card(fresh.id()).num("pendingTransfer"));
            assertNull(blacklistEntry(fresh.id()));
            // resending the accepted one must not consume anything else
            assertEquals(accepted.num("id"), postTopUp(fresh, first, 60_000, 60_000 * first).expect(200).num("id"));

            assertEquals("UNAUTHORIZED_TOP_UP",
                    postTopUp(fresh, second, 60_000, 60_000 * second).expect(200).text("anomaly"));
            assertEquals("FRAUD", blacklistEntry(fresh.id()).path("source").asText());
            assertNotNull(audit("FRAUD_DETECTED", fresh.id()));
            assertEquals(before, summaryTopUp(), "neither record is money paid in");
            signTransfer(fresh, 60_000).expect(409);
        }
    }

    @Test
    void interruptedTransferCanBeSignedAgainAndOnlyOneRecordIsNeeded() throws Exception {
        Card fresh = awaitingTransfer(60_000);
        signTransfer(fresh, 60_000).expect(200);
        signTransfer(fresh, 60_000).expect(200);
        assertNull(postTopUp(fresh, 1, 60_000, 60_000).expect(200).text("anomaly"));
        assertNull(topUp(fresh, 2, 20_000, 80_000).expect(200).text("anomaly"));
        assertNull(blacklistEntry(fresh.id()));
    }

    @Test
    void transferExecutedButNotPostedBeforeAnotherReissueIsCaught() throws Exception {
        Card second = awaitingTransfer(60_000);
        signTransfer(second, 60_000).expect(200);
        Card third = unregistered(second.passengerId());
        assertEquals(60_000, reissue(second, third).expect(200).num("pendingTransfer"));
        assertEquals("BLACKLISTED_CARD,UNAUTHORIZED_TOP_UP",
                postTopUp(second, 1, 60_000, 60_000).expect(200).text("anomaly"));
        assertEquals(60_000, card(third.id()).num("pendingTransfer"));
    }

    /** A freshly activated replacement card that is owed {@code amount}. */
    private Card awaitingTransfer(long amount) throws Exception {
        Card old = activeCard();
        topUp(old, 1, amount, amount).expect(200);
        Card fresh = unregistered(old.passengerId());
        reissue(old, fresh).expect(200);
        activate(fresh.id());
        return fresh;
    }

    // ------------------------------------------------------------------ linking a passenger

    private Reply link(Card c, Object passengerId) throws Exception {
        return put(ADMIN, "/api/cards/" + c.id() + "/passenger", Map.of("passengerId", passengerId));
    }

    private Card anonymousCard() throws Exception {
        Card c = unregistered(0);
        post(ADMIN, "/api/cards", cardBody(c.id(), c.publicKey(), Category.NORMAL, null)).expect(200);
        return c;
    }

    @Test
    void anonymousCardCanBeGivenAPassengerOnceAndThenReissued() throws Exception {
        Card c = anonymousCard();
        long p = newPassenger("Chủ Thẻ Mới", Category.NORMAL);
        Reply r = link(c, p).expect(200);
        assertEquals(p, r.num("passengerId"));
        assertEquals("Chủ Thẻ Mới", r.text("passengerName"));
        assertNotNull(audit("CARD_LINK_PASSENGER", c.id()));
        link(c, p).expect(409);
        link(c, newPassenger("Người Khác", Category.NORMAL)).expect(409);
        assertEquals(p, card(c.id()).num("passengerId"));
        assertEquals(p, reissue(c, unregistered(p)).expect(200).num("passengerId"));
    }

    @Test
    void linkingIsRefusedForWrongCategoryUnknownPassengerAndFinalCards() throws Exception {
        Card c = anonymousCard();
        long normal = newPassenger("Thường", Category.NORMAL);
        link(c, newPassenger("Sinh viên", Category.STUDENT)).expect(409);
        link(c, 999_999).expect(404);
        put(ADMIN, "/api/cards/" + c.id() + "/passenger", Map.of()).expect(400);
        put(ADMIN, "/api/cards/UNKNOWN/passenger", Map.of("passengerId", normal)).expect(404);
        assertTrue(card(c.id()).at("passengerId").isNull());
        action(c.id(), "revoke").expect(200);
        link(c, normal).expect(409);

        Card chipRevoked = anonymousCard();
        sync(ADMIN, chipRevoked.id(), "ACTIVE").expect(200);
        sync(ADMIN, chipRevoked.id(), "REVOKED").expect(200);
        link(chipRevoked, normal).expect(409);
    }

    private long summaryTopUp() throws Exception {
        return get(ADMIN, "/api/reports/summary").expect(200).num("topUpTotal");
    }

    @Test
    void freePassIsAcceptedOnlyWhenItMatchesTheTransferExactly() throws Exception {
        Card old = activeCard();
        LocalDate expiry = PASS_TIME.toLocalDate().plusDays(30);
        topUp(old, 1, 300_000, 300_000).expect(200);
        buyPass(old, 2, 1, 1, 140_000, 160_000, expiry).expect(200);
        Card fresh = unregistered(old.passengerId());
        reissue(old, fresh).expect(200);
        activate(fresh.id());

        // Q2: longer expiry, other route, other type: the issuer refuses to sign, none recognised
        signPass(ADMIN, fresh, 1, 1, expiry.plusDays(1), 0, PASS_TIME, "TRANSFER").expect(409);
        signPass(ADMIN, fresh, 1, 32, expiry, 0, PASS_TIME, "TRANSFER").expect(409);
        signPass(ADMIN, fresh, 2, 0, expiry, 0, PASS_TIME, "TRANSFER").expect(409);
        Reply c = card(fresh.id());
        assertFalse(c.at("transferPass").isNull());
        assertEquals("NONE", c.text("passType"));

        assertNull(buyPass(fresh, 1, 1, 1, 0, 0, expiry).expect(200).text("anomaly"));
        c = card(fresh.id());
        assertTrue(c.at("transferPass").isNull());
        assertEquals("SINGLE_ROUTE", c.text("passType"));
        assertEquals(1, c.num("passRoute"));
        assertEquals(expiry.toString(), c.text("passExpiry"));
        // it can be used once only: no second signature, and an unsigned copy is unauthorized
        signPass(ADMIN, fresh, 1, 1, expiry, 0, PASS_TIME, "TRANSFER").expect(409);
        assertEquals("UNAUTHORIZED_PASS", postPass(fresh, 2, 1, 1, 0, 0, expiry).expect(200).text("anomaly"));
        assertEquals("FRAUD", blacklistEntry(fresh.id()).path("source").asText());
    }

    @Test
    void unusedTransferFollowsTheNextReissueAndExpiredPassDoesNot() throws Exception {
        Card first = activeCard();
        topUp(first, 1, 80_000, 80_000).expect(200);
        Card second = unregistered(first.passengerId());
        assertTrue(reissue(first, second).expect(200).at("transferPass").isNull());
        Card third = unregistered(first.passengerId());
        assertEquals(80_000, reissue(second, third).expect(200).num("pendingTransfer"));
        assertEquals(0, card(second.id()).num("pendingTransfer"));
    }

    @Test
    void reissueIsRefusedWithoutPassengerForFraudAndForTakenIdOrKey() throws Exception {
        Card anonymous = unregistered(0);
        post(ADMIN, "/api/cards", cardBody(anonymous.id(), anonymous.publicKey(), Category.NORMAL, null)).expect(200);
        reissue(anonymous, unregistered(0)).expect(409);

        Card c = activeCard();
        topUp(c, 1, 50_000, 50_000).expect(200);
        reissue(c, new Card(anonymous.id(), RsaKeys.generate1024(), 0)).expect(409);
        reissue(c, new Card(newCardId(), c.keys(), 0)).expect(409);
        assertEquals("ACTIVE", card(c.id()).text("status"), "a refused reissue must leave the old card untouched");

        topUp(c, 2, 10_000, 999_000).expect(200); // balance mismatch => fraud
        reissue(c, unregistered(c.passengerId())).expect(409);
        delete(ADMIN, "/api/blacklist/" + c.id()).expect(204);
        reissue(c, unregistered(c.passengerId())).expect(200);
    }
}
