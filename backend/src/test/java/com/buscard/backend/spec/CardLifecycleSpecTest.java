package com.buscard.backend.spec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import java.security.KeyPairGenerator;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;

/**
 * docs/API.md "Thẻ" and "Danh sách đen": computed status, admin actions from every status, REVOKED/REPLACED final
 * (409), report-lost/revoke blacklist automatically, cancel-lost removes only the loss entry, one entry per card
 * with precedence LOST < MANUAL < FRAUD < REPLACED < REVOKED.
 */
class CardLifecycleSpecTest extends SpecSupport {

    private static final List<String> ACTIONS = List.of("lock", "unlock", "report-lost", "cancel-lost", "revoke");

    /** Each setup yields a fresh card in the named situation. */
    private Map<String, Supplier<SimCard>> setups() {
        Map<String, Supplier<SimCard>> m = new LinkedHashMap<>();
        m.put("NOT_ACTIVATED", () -> newCard("NORMAL"));
        m.put("ACTIVE", this::activeCard);
        m.put("EXPIRED", () -> {
            SimCard c = newCard("NORMAL", today().minusDays(1));
            activate(c.id);
            return c;
        });
        m.put("CHIP_LOCKED", () -> {
            SimCard c = activeCard();
            sync(KIOSK, c.id, "LOCKED", "PIN").expect(200);
            return c;
        });
        m.put("ADMIN_LOCKED", () -> {
            SimCard c = activeCard();
            act(c.id, "lock").expect(200);
            return c;
        });
        m.put("LOST", () -> {
            SimCard c = activeCard();
            act(c.id, "report-lost").expect(200);
            return c;
        });
        m.put("LOST_WHILE_LOCKED", () -> {
            SimCard c = activeCard();
            act(c.id, "lock").expect(200);
            act(c.id, "report-lost").expect(200);
            return c;
        });
        m.put("REVOKED", () -> {
            SimCard c = activeCard();
            act(c.id, "revoke").expect(200);
            return c;
        });
        m.put("REPLACED", () -> {
            SimCard c = activeCard();
            post(ADMIN, "/api/cards/" + c.id + "/reissue", Map.of("newCardId", newCardId(), "publicKeyBase64",
                    new SimCard("X").publicKeyBase64(), "cardExpiry", today().plusYears(2).toString(),
                    "reason", "hỏng")).expect(200);
            return c;
        });
        return m;
    }

    private static final Map<String, String> EXPECTED_STATUS = Map.of(
            "NOT_ACTIVATED", "NOT_ACTIVATED", "ACTIVE", "ACTIVE", "EXPIRED", "EXPIRED", "CHIP_LOCKED", "LOCKED",
            "ADMIN_LOCKED", "LOCKED", "LOST", "LOST", "LOST_WHILE_LOCKED", "LOST", "REVOKED", "REVOKED",
            "REPLACED", "REPLACED");

    @Test
    void computedStatusAndListFilterAgreeForEverySituation() {
        List<String> statuses = List.of("NOT_ACTIVATED", "ACTIVE", "EXPIRED", "LOCKED", "LOST", "REVOKED", "REPLACED");
        for (Map.Entry<String, Supplier<SimCard>> s : setups().entrySet()) {
            SimCard c = s.getValue().get();
            String expected = EXPECTED_STATUS.get(s.getKey());
            assertEquals(expected, card(c.id).path("status").asText(), s.getKey());
            for (String status : statuses) {
                JsonNode items = get(ADMIN, "/api/cards?q=" + c.id + "&status=" + status).expect(200).at("items");
                boolean listed = false;
                for (JsonNode i : items) {
                    listed |= i.path("cardId").asText().equals(c.id);
                }
                assertEquals(status.equals(expected), listed, s.getKey() + " listed under " + status);
            }
        }
    }

    /** What every action must leave behind, whatever code the contract gives it. */
    @Test
    void finalCardsRefuseEveryActionWith409AndStayAsTheyWere() {
        for (String situation : List.of("REVOKED", "REPLACED")) {
            for (String action : ACTIONS) {
                SimCard c = setups().get(situation).get();
                JsonNode before = card(c.id);
                String source = blacklistSource(c.id);
                act(c.id, action).expect(409);
                JsonNode after = card(c.id);
                assertEquals(before.path("status"), after.path("status"), situation + " " + action);
                assertEquals(before.path("adminStatus"), after.path("adminStatus"), situation + " " + action);
                assertEquals(source, blacklistSource(c.id), situation + " " + action);
            }
            SimCard c = setups().get(situation).get();
            put(ADMIN, "/api/cards/" + c.id + "/passenger", Map.of("passengerId", passenger("NORMAL"))).expect(409);
            delete(ADMIN, "/api/blacklist/" + c.id).expect(409);
            post(ADMIN, "/api/blacklist", Map.of("cardId", c.id, "reason", "x")).expect(409);
        }
    }

    @Test
    void lockAndUnlock() {
        SimCard c = activeCard();
        JsonNode locked = act(c.id, "lock").expect(200).body();
        assertEquals("LOCKED", locked.path("status").asText());
        assertEquals("LOCKED", locked.path("adminStatus").asText());
        // the chip saying ACTIVE does not lift an admin lock
        sync(KIOSK, c.id, "ACTIVE", "NONE").expect(200);
        assertEquals("LOCKED", card(c.id).path("status").asText());
        JsonNode unlocked = act(c.id, "unlock").expect(200).body();
        assertEquals("ACTIVE", unlocked.path("status").asText());
        assertEquals("NORMAL", unlocked.path("adminStatus").asText());
    }

    @Test
    void adminUnlockDoesNotOverrideAPinLockedChip() {
        SimCard c = setups().get("CHIP_LOCKED").get();
        Res r = act(c.id, "unlock");
        assertTrue(r.status() == 409 || r.status() == 200, r.raw());
        assertEquals("LOCKED", card(c.id).path("status").asText(), "chip is still PIN-locked");
    }

    @Test
    void lostCardsStayLostAndBlacklistedUnderLockAndUnlock() {
        for (String situation : List.of("LOST", "LOST_WHILE_LOCKED")) {
            for (String action : List.of("lock", "unlock", "report-lost")) {
                SimCard c = setups().get(situation).get();
                Res r = act(c.id, action);
                assertTrue(r.status() == 200 || r.status() == 409, situation + " " + action + " " + r.raw());
                assertEquals("LOST", card(c.id).path("status").asText(), situation + " " + action);
                assertEquals("LOST", blacklistSource(c.id), situation + " " + action);
            }
        }
    }

    @Test
    void reportLostBlacklistsAndCancelLostRestoresThePreviousLock() {
        SimCard c = activeCard();
        JsonNode lost = act(c.id, "report-lost").expect(200).body();
        assertEquals("LOST", lost.path("status").asText());
        assertTrue(lost.path("blacklisted").asBoolean());
        assertEquals("LOST", blacklistSource(c.id));
        JsonNode back = act(c.id, "cancel-lost").expect(200).body();
        assertEquals("ACTIVE", back.path("status").asText());
        assertFalse(back.path("blacklisted").asBoolean());
        assertNull(blacklistEntry(c.id));

        SimCard l = setups().get("LOST_WHILE_LOCKED").get();
        JsonNode stillLocked = act(l.id, "cancel-lost").expect(200).body();
        assertEquals("LOCKED", stillLocked.path("status").asText(), "cancelling a loss must not unlock");
        assertNull(blacklistEntry(l.id));
    }

    @Test
    void cancelLostOnACardThatIsNotLostChangesNothing() {
        for (String situation : List.of("ACTIVE", "ADMIN_LOCKED", "NOT_ACTIVATED")) {
            SimCard c = setups().get(situation).get();
            JsonNode before = card(c.id);
            Res r = act(c.id, "cancel-lost");
            assertTrue(r.status() == 409 || r.status() == 200, r.raw());
            assertEquals(before.path("status"), card(c.id).path("status"), situation);
        }
    }

    @Test
    void revokeFromEveryNonFinalSituationIsFinalAndBlacklisted() {
        for (String situation : List.of("NOT_ACTIVATED", "ACTIVE", "EXPIRED", "CHIP_LOCKED", "ADMIN_LOCKED", "LOST",
                "LOST_WHILE_LOCKED")) {
            SimCard c = setups().get(situation).get();
            JsonNode r = act(c.id, "revoke").expect(200).body();
            assertEquals("REVOKED", r.path("status").asText(), situation);
            assertEquals("REVOKED", r.path("adminStatus").asText(), situation);
            assertEquals("REVOKED", blacklistSource(c.id), situation);
            act(c.id, "unlock").expect(409);
            act(c.id, "cancel-lost").expect(409);
        }
    }

    @Test
    void reportLostWorksFromEveryNonFinalNonLostSituation() {
        for (String situation : List.of("NOT_ACTIVATED", "ACTIVE", "EXPIRED", "CHIP_LOCKED", "ADMIN_LOCKED")) {
            SimCard c = setups().get(situation).get();
            assertEquals("LOST", act(c.id, "report-lost").expect(200).body().path("status").asText(), situation);
            assertEquals("LOST", blacklistSource(c.id), situation);
        }
    }

    @Test
    void cardRevokedOnTheChipIsNotRevivedByAdminActions() {
        // status REVOKED can also come from the chip; the contract says a REVOKED card cannot change any more
        for (String action : List.of("lock", "report-lost")) {
            SimCard c = activeCard();
            sync(ADMIN, c.id, "REVOKED", "ADMIN").expect(200);
            assertEquals("REVOKED", card(c.id).path("status").asText());
            act(c.id, action);
            assertEquals("REVOKED", card(c.id).path("status").asText(),
                    "action " + action + " changed the status of a REVOKED card");
        }
    }

    // ------------------------------------------------------------------ blacklist precedence

    @Test
    void lossReportNeverWeakensAStrongerBanAndCancellingItKeepsThatBan() {
        SimCard m = activeCard();
        post(ADMIN, "/api/blacklist", Map.of("cardId", m.id, "reason", "thủ công")).expect(200);
        act(m.id, "report-lost").expect(200);
        assertEquals("MANUAL", blacklistSource(m.id));
        act(m.id, "cancel-lost").expect(200);
        assertEquals("MANUAL", blacklistSource(m.id));
        JsonNode j = card(m.id);
        assertTrue(j.path("blacklisted").asBoolean());

        SimCard f = activeCard();
        postRec(TERMINAL, f.next(TOP_UP, 5_000, 0, 0, now().minusMinutes(5), 0)).expect(200); // no voucher
        assertEquals("FRAUD", blacklistSource(f.id));
        act(f.id, "report-lost").expect(200);
        assertEquals("FRAUD", blacklistSource(f.id));
        act(f.id, "cancel-lost").expect(200);
        assertEquals("FRAUD", blacklistSource(f.id));
        act(f.id, "revoke").expect(200);
        assertEquals("REVOKED", blacklistSource(f.id));
    }

    @Test
    void manualBanUpgradesALossEntryAndSurvivesCancel() {
        SimCard c = setups().get("LOST").get();
        JsonNode e = post(ADMIN, "/api/blacklist", Map.of("cardId", c.id, "reason", "nghi gian lận")).expect(200).body();
        assertEquals("MANUAL", e.path("source").asText());
        assertEquals(ADMIN, e.path("createdBy").asText());
        delete(ADMIN, "/api/blacklist/" + c.id).expect(409); // still reported lost
        act(c.id, "cancel-lost").expect(200);
        assertEquals("MANUAL", blacklistSource(c.id));
        delete(ADMIN, "/api/blacklist/" + c.id).expect(204);
        assertNull(blacklistEntry(c.id));
    }

    @Test
    void addingAnEqualOrWeakerReasonIs409AndThereIsOneEntryPerCard() {
        SimCard c = activeCard();
        post(ADMIN, "/api/blacklist", Map.of("cardId", c.id, "reason", "lần 1")).expect(200);
        post(ADMIN, "/api/blacklist", Map.of("cardId", c.id, "reason", "lần 2")).expect(409);
        long entries = 0;
        for (JsonNode e : get(TERMINAL, "/api/blacklist").expect(200).body()) {
            entries += e.path("cardId").asText().equals(c.id) ? 1 : 0;
        }
        assertEquals(1, entries);
        assertEquals("lần 1", blacklistEntry(c.id).path("reason").asText());

        SimCard f = activeCard();
        postRec(TERMINAL, f.next(TOP_UP, 5_000, 0, 0, now().minusMinutes(5), 0)).expect(200);
        post(ADMIN, "/api/blacklist", Map.of("cardId", f.id, "reason", "x")).expect(409);
        assertEquals("FRAUD", blacklistSource(f.id));
    }

    @Test
    void removingEntries() {
        SimCard f = activeCard();
        postRec(TERMINAL, f.next(TOP_UP, 5_000, 0, 0, now().minusMinutes(5), 0)).expect(200);
        delete(ADMIN, "/api/blacklist/" + f.id).expect(204);
        assertNull(blacklistEntry(f.id));
        assertFalse(card(f.id).path("blacklisted").asBoolean());

        SimCard clean = activeCard();
        delete(ADMIN, "/api/blacklist/" + clean.id).expect(404);
        delete(ADMIN, "/api/blacklist/NOSUCHCARD99").expect(404);
        post(ADMIN, "/api/blacklist", Map.of("cardId", "NOSUCHCARD99", "reason", "x")).expect(404);
    }

    @Test
    void concurrentManualBansCreateOneEntry() throws Exception {
        SimCard c = activeCard();
        List<Res> results = concurrently(5, i -> () -> post(ADMIN, "/api/blacklist",
                Map.of("cardId", c.id, "reason", "song song " + i)));
        assertEquals(1, results.stream().filter(r -> r.status() == 200).count(), results.toString());
        results.stream().filter(r -> r.status() != 200).forEach(r -> r.expect(409));
    }

    // ------------------------------------------------------------------ expiry boundary

    @Test
    void cardIsActiveThroughItsExpiryDayAndExpiredAtMidnight() {
        LocalDate day = today().plusDays(40);
        SimCard c = newCard("NORMAL", day);
        activate(c.id);
        travelTo(day.atTime(LocalTime.of(23, 59, 59)));
        assertEquals("ACTIVE", card(c.id).path("status").asText());
        assertTrue(listed(c.id, "ACTIVE"));
        assertFalse(listed(c.id, "EXPIRED"));
        travelTo(day.plusDays(1).atStartOfDay());
        assertEquals("EXPIRED", card(c.id).path("status").asText());
        assertTrue(listed(c.id, "EXPIRED"));
        assertFalse(listed(c.id, "ACTIVE"));
        // an admin lock still wins over expiry
        act(c.id, "lock").expect(200);
        assertEquals("LOCKED", card(c.id).path("status").asText());
    }

    private boolean listed(String cardId, String status) {
        for (JsonNode i : get(ADMIN, "/api/cards?q=" + cardId + "&status=" + status).expect(200).at("items")) {
            if (i.path("cardId").asText().equals(cardId)) {
                return true;
            }
        }
        return false;
    }

    // ------------------------------------------------------------------ registration & passenger link

    @Test
    void registrationRules() throws Exception {
        long student = passenger("STUDENT");
        SimCard a = new SimCard(newCardId());
        post(ADMIN, "/api/cards", cardBody(a, "STUDENT", null, today().plusYears(1))).expect(409);
        post(ADMIN, "/api/cards", cardBody(a, "NORMAL", student, today().plusYears(1))).expect(409);
        post(ADMIN, "/api/cards", cardBody(a, "ELDERLY", student, today().plusYears(1))).expect(409);
        JsonNode ok = post(ADMIN, "/api/cards", cardBody(a, "STUDENT", student, today().plusYears(1)))
                .expect(200).body();
        assertEquals("NOT_ACTIVATED", ok.path("status").asText());
        assertEquals(0, ok.path("balance").asLong());
        assertEquals(student, ok.path("passengerId").asLong());

        post(ADMIN, "/api/cards", cardBody(new SimCard(a.id), "NORMAL", null, today().plusYears(1))).expect(409);
        post(ADMIN, "/api/cards", cardBody(new SimCard(newCardId(), a.keys), "NORMAL", null, today().plusYears(1)))
                .expect(409);

        KeyPairGenerator g = KeyPairGenerator.getInstance("RSA");
        g.initialize(2048);
        SimCard big = new SimCard(newCardId(), g.generateKeyPair());
        post(ADMIN, "/api/cards", cardBody(big, "NORMAL", null, today().plusYears(1))).expect(400);
        for (String badId : List.of("ABCDEFGHIJKLMNOPQ", "AB CD", "AB/CD", "Thẻ01", "")) {
            Map<String, Object> body = cardBody(new SimCard("X"), "NORMAL", null, today().plusYears(1));
            body.put("cardId", badId);
            post(ADMIN, "/api/cards", body).expect(400);
        }
        post(ADMIN, "/api/cards", cardBody(new SimCard(newCardId()), "NORMAL", 987_654_321L, today().plusYears(1)))
                .expect(404);
    }

    @Test
    void passengerCanBeLinkedOnceWithAMatchingCategory() {
        SimCard c = anonymousCard();
        long elderly = passenger("ELDERLY");
        long normal = passenger("NORMAL");
        put(ADMIN, "/api/cards/" + c.id + "/passenger", Map.of("passengerId", elderly)).expect(409);
        put(ADMIN, "/api/cards/" + c.id + "/passenger", Map.of("passengerId", 987_654_321L)).expect(404);
        assertEquals(normal, put(ADMIN, "/api/cards/" + c.id + "/passenger", Map.of("passengerId", normal))
                .expect(200).num("passengerId"));
        put(ADMIN, "/api/cards/" + c.id + "/passenger", Map.of("passengerId", passenger("NORMAL"))).expect(409);
        assertEquals(normal, card(c.id).path("passengerId").asLong());
    }

    @Test
    void searchFindsCardsByIdOwnerNameAndPhone() {
        long p = post(ADMIN, "/api/passengers", Map.of("fullName", "Phạm Thị Tìm Kiếm", "dateOfBirth", "1980-01-01",
                "phone", "0911222333", "category", "NORMAL")).expect(200).num("id");
        SimCard c = new SimCard(newCardId());
        post(ADMIN, "/api/cards", cardBody(c, "NORMAL", p, today().plusYears(1))).expect(200);
        for (String q : List.of(c.id, c.id.toLowerCase(), "tìm kiếm", "0911222333")) {
            get(KIOSK, "/api/cards?q=" + enc(q)).expect(403); // Q2: the card list is for admins only
            JsonNode items = get(ADMIN, "/api/cards?q=" + enc(q)).expect(200).at("items");
            List<String> ids = new ArrayList<>();
            items.forEach(i -> ids.add(i.path("cardId").asText()));
            assertTrue(ids.contains(c.id), q + " -> " + ids);
        }
        Map<String, Object> none = new HashMap<>();
        assertEquals(0, get(ADMIN, "/api/cards?q=" + enc("không-có-ai-như-vậy")).expect(200).num("total"),
                none.toString());
    }
}
