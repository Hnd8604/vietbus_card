package com.buscard.backend.spec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * CLAUDE.md: balance and txCounter in the backend only follow card-signed records. docs/API.md "Giao dịch & đối
 * soát": resend 200, same counter different content 409 + FRAUD, bad signature 403, unknown card 404, late records
 * accepted without lowering balance/counter, anomaly codes, pass price checks.
 */
class MoneyInvariantSpecTest extends SpecSupport {

    private void assertMoney(SimCard c, long balance, long counter) {
        JsonNode j = card(c.id);
        assertEquals(balance, j.path("balance").asLong(), "balance of " + c.id);
        assertEquals(counter, j.path("lastTxCounter").asLong(), "counter of " + c.id);
    }

    /** Top-up 100,000 then two flat rides on route 1: counters 1..3. */
    private List<Rec> threeRecords(SimCard c, LocalDateTime t) {
        signTopUp(KIOSK, c.id, 100_000, t).expect(200);
        return List.of(c.next(TOP_UP, 100_000, 0, 0, t, 0),
                c.next(TAP_IN, 7_000, FLAT_ROUTE, 101, t.plusMinutes(5), 0),
                c.next(TAP_IN, 7_000, FLAT_ROUTE, 103, t.plusMinutes(40), 0));
    }

    // ------------------------------------------------------------------ signatures

    @Test
    void recordSignedByAnotherKeyIs403AndLeavesNoTrace() {
        SimCard victim = activeCard();
        SimCard impostor = new SimCard(victim.id); // same id, its own key
        long before = maxAuditId();
        Rec forged = impostor.next(TOP_UP, 500_000, 0, 0, now().minusMinutes(3), 0);
        postRec(TERMINAL, forged).expect(403);
        assertMoney(victim, 0, 0);
        assertTrue(txOf(victim.id).isEmpty());
        assertNull(blacklistEntry(victim.id), "a forgery proves nothing about the real card");
        assertTrue(auditSince(before).stream().anyMatch(a -> !a.path("success").asBoolean(true)
                && a.toString().contains(victim.id)), "bad signature is a journaled security event");
    }

    @Test
    void anyBitFlipAfterSigningIs403() {
        SimCard c = activeCard();
        Rec good = threeRecords(c, now().minusHours(2)).get(0);
        for (int offset : new int[] {0, 16, 20, 21, 24, 25, 28, 29, 31, 33, 38, 39}) {
            byte[] raw = good.raw().clone();
            raw[offset] ^= 0x01;
            Map<String, Object> body = new HashMap<>();
            body.put("rawBase64", b64(raw));
            body.put("signatureBase64", b64(good.sig()));
            Res r = post(TERMINAL, "/api/transactions", body);
            assertTrue(r.status() == 403 || r.status() == 400 || r.status() == 404,
                    "flipped byte " + offset + " -> " + r.status() + " " + r.raw());
        }
        byte[] sig = good.sig().clone();
        sig[127] ^= 0x01;
        Map<String, Object> body = new HashMap<>();
        body.put("rawBase64", b64(good.raw()));
        body.put("signatureBase64", b64(sig));
        post(TERMINAL, "/api/transactions", body).expect(403);
        assertMoney(c, 0, 0);
        assertTrue(txOf(c.id).isEmpty());
    }

    @Test
    void recordOfAnUnknownCardIs404() {
        SimCard ghost = new SimCard(newCardId());
        postRec(TERMINAL, ghost.next(TAP_IN, 0, FLAT_ROUTE, 101, now(), 0)).expect(404);
    }

    @Test
    void wrongLengthsAndUndecodableFieldsAre400() {
        SimCard c = activeCard();
        Rec r = c.signedRec(1, TOP_UP, 1_000, 1_000, 0, 0, now(), 0);
        String raw = b64(r.raw());
        String sig = b64(r.sig());
        List<Map<String, Object>> bad = new ArrayList<>();
        bad.add(Map.of("rawBase64", b64(java.util.Arrays.copyOf(r.raw(), 39)), "signatureBase64", sig));
        bad.add(Map.of("rawBase64", b64(java.util.Arrays.copyOf(r.raw(), 41)), "signatureBase64", sig));
        bad.add(Map.of("rawBase64", raw, "signatureBase64", b64(java.util.Arrays.copyOf(r.sig(), 127))));
        bad.add(Map.of("rawBase64", raw, "signatureBase64", b64(java.util.Arrays.copyOf(r.sig(), 256))));
        bad.add(Map.of("rawBase64", "!!!not-base64!!!", "signatureBase64", sig));
        bad.add(Map.of("rawBase64", raw, "signatureBase64", "%%%"));
        bad.add(Map.of("rawBase64", "", "signatureBase64", sig));
        bad.add(Map.of("signatureBase64", sig));
        bad.add(Map.of("rawBase64", raw));
        for (Map<String, Object> body : bad) {
            post(TERMINAL, "/api/transactions", body).expect(400);
        }
        // validly signed but impossible content: type 9, month 13, counter 0, no date
        Rec[] impossible = {
                signRaw(c, encode(c.id, 1, 9, 1_000, 1_000, 0, 0, now(), 0)),
                signRaw(c, patch(encode(c.id, 1, TOP_UP, 1_000, 1_000, 0, 0, now(), 0), 35, 13)),
                signRaw(c, encode(c.id, 0, TOP_UP, 1_000, 1_000, 0, 0, now(), 0)),
                signRaw(c, zeroDate(encode(c.id, 1, TOP_UP, 1_000, 1_000, 0, 0, now(), 0))),
        };
        for (Rec rec : impossible) {
            postRec(TERMINAL, rec).expect(400);
        }
        assertMoney(c, 0, 0);
    }

    private static Rec signRaw(SimCard c, byte[] raw) {
        return new Rec(0, 0, raw, rsaSign(c.keys.getPrivate(), raw));
    }

    private static byte[] patch(byte[] raw, int offset, int value) {
        raw[offset] = (byte) value;
        return raw;
    }

    private static byte[] zeroDate(byte[] raw) {
        for (int i = 33; i < 39; i++) {
            raw[i] = 0;
        }
        return raw;
    }

    // ------------------------------------------------------------------ replay, conflict, order

    @Test
    void exactResendReturnsTheStoredRecordAndChangesNothing() {
        SimCard c = activeCard();
        List<Rec> recs = threeRecords(c, now().minusHours(3));
        recs.forEach(r -> postRec(TERMINAL, r).expect(200));
        Res again = postRec(KIOSK, recs.get(1)).expect(200);
        assertEquals(txAt(c.id, 2).path("id").asLong(), again.num("id"));
        assertEquals(2, again.num("txCounter"));
        assertEquals(3, txOf(c.id).size());
        assertMoney(c, 86_000, 3);
        assertNull(blacklistEntry(c.id));
    }

    @Test
    void parallelResendsStoreOneRecord() throws Exception {
        SimCard c = activeCard();
        Rec only = threeRecords(c, now().minusHours(3)).get(0);
        List<Res> results = concurrently(8, i -> () -> postRec(i % 2 == 0 ? TERMINAL : KIOSK, only));
        long ids = results.stream().peek(r -> r.expect(200)).map(r -> r.num("id")).distinct().count();
        assertEquals(1, ids);
        assertEquals(1, txOf(c.id).size());
        assertMoney(c, 100_000, 1);
    }

    @Test
    void sameCounterDifferentSignedContentIs409FraudAndTheFirstRecordStands() {
        SimCard c = activeCard();
        LocalDateTime t = now().minusHours(3);
        List<Rec> recs = threeRecords(c, t);
        recs.forEach(r -> postRec(TERMINAL, r).expect(200));
        // a cloned chip spends the same counter differently
        Rec clone = c.signedRec(3, TAP_IN, 1_000, 92_000, FLAT_ROUTE, 104, t.plusMinutes(41), 0);
        postRec(TERMINAL, clone).expect(409);
        assertEquals("FRAUD", blacklistSource(c.id));
        assertMoney(c, 86_000, 3);
        assertEquals(7_000, txAt(c.id, 3).path("amount").asLong());
        // the original may still be resent safely
        postRec(TERMINAL, recs.get(2)).expect(200);
        assertEquals(3, txOf(c.id).size());
    }

    @Test
    void concurrentConflictingRecordsKeepExactlyOneAndBanTheCard() throws Exception {
        SimCard c = activeCard();
        LocalDateTime t = now().minusHours(3);
        List<Rec> recs = threeRecords(c, t);
        postRec(TERMINAL, recs.get(0)).expect(200);
        Rec a = c.signedRec(2, TAP_IN, 7_000, 93_000, FLAT_ROUTE, 101, t.plusMinutes(5), 0);
        Rec b = c.signedRec(2, TAP_IN, 8_000, 92_000, 32, 3201, t.plusMinutes(5), 0);
        List<Res> results = concurrently(2, i -> () -> postRec(TERMINAL, i == 0 ? a : b));
        assertEquals(List.of(200, 409), results.stream().map(Res::status).sorted().toList(), results.toString());
        Res winner = results.stream().filter(r -> r.status() == 200).findFirst().orElseThrow();
        assertEquals(winner.num("amount"), txAt(c.id, 2).path("amount").asLong());
        assertEquals(2, txOf(c.id).size());
        assertEquals("FRAUD", blacklistSource(c.id));
        assertMoney(c, winner.num("balanceAfter"), 2);
    }

    @Test
    void conflictWithAnInvalidSignatureIs403AndDoesNotBan() {
        SimCard c = activeCard();
        List<Rec> recs = threeRecords(c, now().minusHours(3));
        postRec(TERMINAL, recs.get(0)).expect(200);
        byte[] raw = encode(c.id, 1, TOP_UP, 900_000, 900_000, 0, 0, now().minusHours(3), 0);
        Map<String, Object> body = new HashMap<>();
        body.put("rawBase64", b64(raw));
        body.put("signatureBase64", b64(recs.get(0).sig()));
        post(TERMINAL, "/api/transactions", body).expect(403);
        assertNull(blacklistEntry(c.id));
        assertMoney(c, 100_000, 1);
    }

    @Test
    void anyArrivalOrderEndsInTheSameStateWithNoAnomalies() {
        int[][] orders = {{3, 1, 2}, {2, 3, 1}, {3, 2, 1}, {1, 3, 2}};
        for (int[] order : orders) {
            SimCard c = activeCard();
            List<Rec> recs = threeRecords(c, now().minusHours(4));
            for (int i : order) {
                postRec(TERMINAL, recs.get(i - 1)).expect(200);
            }
            assertMoney(c, 86_000, 3);
            for (JsonNode t : txOf(c.id)) {
                assertNull(anomaly(t), "order " + java.util.Arrays.toString(order) + ": " + t);
            }
            assertNull(blacklistEntry(c.id));
        }
    }

    @Test
    void lateRecordsNeverMoveBalanceOrCounterBackwards() {
        SimCard c = activeCard();
        List<Rec> recs = threeRecords(c, now().minusHours(4));
        postRec(TERMINAL, recs.get(2)).expect(200);
        assertMoney(c, 86_000, 3);
        assertTrue(hasAnomaly(txAt(c.id, 3), "COUNTER_GAP"));
        // record 1 has a higher balance than record 3: the card must keep record 3's
        postRec(TERMINAL, recs.get(0)).expect(200);
        assertMoney(c, 86_000, 3);
        assertTrue(hasAnomaly(txAt(c.id, 3), "COUNTER_GAP"), "2 still missing");
        postRec(TERMINAL, recs.get(1)).expect(200);
        assertMoney(c, 86_000, 3);
        assertNull(anomaly(txAt(c.id, 3)), "gap cleared once filled");
    }

    @Test
    void balanceThatDoesNotFollowItsNeighboursIsFraudInEitherArrivalOrder() {
        // forward: record 2 claims money from nowhere
        SimCard a = activeCard();
        LocalDateTime t = now().minusHours(5);
        signTopUp(KIOSK, a.id, 10_000, t).expect(200);
        postRec(TERMINAL, a.next(TOP_UP, 10_000, 0, 0, t, 0)).expect(200);
        Rec inflated = a.signedRec(2, TAP_IN, 7_000, 503_000, FLAT_ROUTE, 101, t.plusMinutes(1), 0);
        JsonNode tx = postRec(TERMINAL, inflated).expect(200).body();
        assertTrue(hasAnomaly(tx, "BALANCE_MISMATCH"), tx.toString());
        assertEquals("FRAUD", blacklistSource(a.id));

        // backward: the contradicting earlier record arrives last
        SimCard b = activeCard();
        signTopUp(KIOSK, b.id, 10_000, t).expect(200);
        Rec second = b.signedRec(2, TAP_IN, 7_000, 3_000, FLAT_ROUTE, 101, t.plusMinutes(1), 0);
        postRec(TERMINAL, second).expect(200);
        assertNull(blacklistEntry(b.id));
        // a first record that does not start from zero
        Rec fromNowhere = b.signedRec(1, TOP_UP, 10_000, 60_000, 0, 0, t, 0);
        JsonNode late = postRec(TERMINAL, fromNowhere).expect(200).body();
        assertTrue(hasAnomaly(late, "BALANCE_MISMATCH"), late.toString());
        assertEquals("FRAUD", blacklistSource(b.id));
        assertTrue(hasAnomaly(txAt(b.id, 2), "BALANCE_MISMATCH"));
    }

    @Test
    void recordsOfBlacklistedCardsAndFromTheFutureAreKeptButFlagged() {
        SimCard c = activeCard();
        post(ADMIN, "/api/blacklist", Map.of("cardId", c.id, "reason", "nghi vấn")).expect(200);
        JsonNode tx = postRec(TERMINAL, c.next(TAP_IN, 0, FLAT_ROUTE, 101, now().minusMinutes(1), 0))
                .expect(200).body();
        assertTrue(hasAnomaly(tx, "BLACKLISTED_CARD"), tx.toString());

        SimCard d = activeCard();
        JsonNode future = postRec(TERMINAL, d.next(TAP_IN, 0, FLAT_ROUTE, 101, now().plusDays(1), 0))
                .expect(200).body();
        assertTrue(hasAnomaly(future, "FUTURE_TIME"), future.toString());
        JsonNode past = postRec(TERMINAL, d.next(TAP_IN, 0, FLAT_ROUTE, 101, now().minusMinutes(1), 0))
                .expect(200).body();
        assertFalse(hasAnomaly(past, "FUTURE_TIME"), past.toString());
    }

    @Test
    void anomalyFilterListsOnlyFlaggedRecords() {
        SimCard c = activeCard();
        postRec(TERMINAL, c.next(TAP_IN, 0, FLAT_ROUTE, 101, now().plusDays(2), 0)).expect(200);
        JsonNode items = get(ADMIN, "/api/transactions?anomaly=true&cardId=" + c.id).expect(200).at("items");
        assertEquals(1, items.size());
        for (JsonNode t : get(ADMIN, "/api/transactions?anomaly=true&size=500").expect(200).at("items")) {
            assertNotNull(anomaly(t), t.toString());
        }
    }

    // ------------------------------------------------------------------ monthly pass

    private long passPrice(String type, Integer route, String category) {
        return get(KIOSK, "/api/passes/pricing?type=" + type + (route == null ? "" : "&routeId=" + route)
                + "&category=" + category).expect(200).num("price");
    }

    private SimCard fundedCard(String category, long amount) {
        SimCard c = activeCard(category);
        LocalDateTime t = now().minusHours(6);
        topUp(c, amount, t).expect(200);
        return c;
    }

    @Test
    void passPaidOneDongShortIsFlaggedAndNotRecognised() {
        long price = passPrice("SINGLE_ROUTE", FLAT_ROUTE, "STUDENT");
        SimCard c = fundedCard("STUDENT", 500_000);
        LocalDateTime t = now().minusHours(5);
        // Q2: the issuer refuses to sign a wrong price, so the purchase is unauthorized (and the card banned)
        signPass(KIOSK, c.id, PASS_SINGLE, FLAT_ROUTE, t.toLocalDate().plusDays(30), price - 1, t, null).expect(409);
        JsonNode tx = postPass(KIOSK, c.next(BUY_PASS, price - 1, FLAT_ROUTE, 0, t, PASS_SINGLE),
                "SINGLE_ROUTE", FLAT_ROUTE, t.toLocalDate().plusDays(30)).expect(200).body();
        assertTrue(hasAnomaly(tx, "UNAUTHORIZED_PASS"), tx.toString());
        assertEquals("FRAUD", blacklistSource(c.id));
        JsonNode j = card(c.id);
        assertTrue(j.path("passExpiry").isNull(), "underpaid pass not recorded: " + j);
        assertEquals("NONE", j.path("passType").asText());
        // the money did leave the chip: balance follows the signed record
        assertEquals(500_000 - price + 1, j.path("balance").asLong());

        // a correctly paid pass, on a card that is not banned (Q2: the banned one gets no more signatures)
        SimCard d = fundedCard("STUDENT", 500_000);
        signPass(KIOSK, d.id, PASS_SINGLE, FLAT_ROUTE, t.toLocalDate().plusDays(30), price, t.plusMinutes(1), null)
                .expect(200);
        JsonNode ok = postPass(KIOSK, d.next(BUY_PASS, price, FLAT_ROUTE, 0, t.plusMinutes(1), PASS_SINGLE),
                "SINGLE_ROUTE", FLAT_ROUTE, t.toLocalDate().plusDays(30)).expect(200).body();
        assertNull(anomaly(ok), ok.toString());
        assertEquals("SINGLE_ROUTE", card(d.id).path("passType").asText());
        assertEquals(FLAT_ROUTE, card(d.id).path("passRoute").asInt());
    }

    @Test
    void signedPassTypeAndRouteWinOverTheClientClaim() {
        long price = passPrice("SINGLE_ROUTE", FLAT_ROUTE, "NORMAL");
        SimCard c = fundedCard("NORMAL", 500_000);
        LocalDateTime t = now().minusHours(5);
        signPass(KIOSK, c.id, PASS_SINGLE, FLAT_ROUTE, t.toLocalDate().plusDays(30), price, t, null).expect(200); // Q2
        JsonNode tx = postPass(KIOSK, c.next(BUY_PASS, price, FLAT_ROUTE, 0, t, PASS_SINGLE),
                "INTERLINE", 32, t.toLocalDate().plusDays(30)).expect(200).body();
        assertNull(anomaly(tx), tx.toString());
        JsonNode j = card(c.id);
        assertEquals("SINGLE_ROUTE", j.path("passType").asText());
        assertEquals(FLAT_ROUTE, j.path("passRoute").asInt());
    }

    @Test
    void claimingMoreThanOneMonthIsFlaggedAndCapped() {
        long price = passPrice("INTERLINE", null, "NORMAL");
        SimCard c = fundedCard("NORMAL", 500_000);
        LocalDateTime t = now().minusHours(5);
        LocalDate claimed = t.toLocalDate().plusDays(365);
        // Q2: the issuer signs at most 30 days, so a year-long purchase is unauthorized and not recognised
        signPass(KIOSK, c.id, PASS_INTERLINE, 0, claimed, price, t, null).expect(409);
        JsonNode tx = postPass(KIOSK, c.next(BUY_PASS, price, 0, 0, t, PASS_INTERLINE), "INTERLINE", 0, claimed)
                .expect(200).body();
        assertTrue(hasAnomaly(tx, "UNAUTHORIZED_PASS"), tx.toString());
        JsonNode j = card(c.id);
        assertTrue(j.path("passExpiry").isNull() || !LocalDate.parse(j.path("passExpiry").asText())
                .isAfter(t.toLocalDate().plusDays(31)), "capped to about a month: " + j);
    }

    @Test
    void renewalOfTheSamePassAddsAMonthAndChangingTypeStartsFromThePurchaseDay() {
        long single = passPrice("SINGLE_ROUTE", FLAT_ROUTE, "NORMAL");
        long interline = passPrice("INTERLINE", null, "NORMAL");
        SimCard c = fundedCard("NORMAL", 1_000_000);
        LocalDateTime t = now().minusHours(5);
        LocalDate first = t.toLocalDate().plusDays(30);
        signPass(KIOSK, c.id, PASS_SINGLE, FLAT_ROUTE, first, single, t, null).expect(200); // Q2
        postPass(KIOSK, c.next(BUY_PASS, single, FLAT_ROUTE, 0, t, PASS_SINGLE), "SINGLE_ROUTE", FLAT_ROUTE, first)
                .expect(200);
        LocalDate renewed = first.plusDays(30);
        signPass(KIOSK, c.id, PASS_SINGLE, FLAT_ROUTE, renewed, single, t.plusMinutes(1), null).expect(200);
        JsonNode r = postPass(KIOSK, c.next(BUY_PASS, single, FLAT_ROUTE, 0, t.plusMinutes(1), PASS_SINGLE),
                "SINGLE_ROUTE", FLAT_ROUTE, renewed).expect(200).body();
        assertNull(anomaly(r), "a renewal adds to the remaining time: " + r);
        assertEquals(renewed.toString(), card(c.id).path("passExpiry").asText());

        // switching to interline does not inherit the 60 days left: Q2, the issuer refuses to sign that, and
        // the expiry it does sign wins over what the terminal claims
        signPass(KIOSK, c.id, PASS_INTERLINE, 0, renewed.plusDays(30), interline, t.plusMinutes(2), null).expect(409);
        signPass(KIOSK, c.id, PASS_INTERLINE, 0, t.toLocalDate().plusDays(30), interline, t.plusMinutes(2), null)
                .expect(200);
        JsonNode s = postPass(KIOSK, c.next(BUY_PASS, interline, 0, 0, t.plusMinutes(2), PASS_INTERLINE),
                "INTERLINE", 0, renewed.plusDays(30)).expect(200).body();
        assertNull(anomaly(s), s.toString());
        JsonNode j = card(c.id);
        assertEquals("INTERLINE", j.path("passType").asText());
        assertTrue(!LocalDate.parse(j.path("passExpiry").asText()).isAfter(t.toLocalDate().plusDays(31)), j.toString());
    }

    @Test
    void withheldEarlierRecordDoesNotLetAClientClaimAYearsLongPass() {
        long price = passPrice("INTERLINE", null, "NORMAL");
        SimCard c = fundedCard("NORMAL", 500_000);                                        // counter 1
        LocalDateTime t = now().minusHours(5);
        Rec withheld = c.next(TAP_IN, 7_000, FLAT_ROUTE, 101, t, 0);                     // counter 2, held back
        Rec pass = c.next(BUY_PASS, price, 0, 0, t.plusMinutes(5), PASS_INTERLINE);       // counter 3
        LocalDate claimed = t.toLocalDate().plusYears(10);
        signPass(KIOSK, c.id, PASS_INTERLINE, 0, claimed, price, t.plusMinutes(5), null).expect(409); // Q2
        postPass(KIOSK, pass, "INTERLINE", 0, claimed).expect(200);
        postRec(TERMINAL, withheld).expect(200);
        // the gap is filled and shows no earlier pass: one paid month cannot be a ten-year pass
        JsonNode tx = txAt(c.id, 3);
        JsonNode expiry = card(c.id).path("passExpiry");
        LocalDate recorded = expiry.isNull() ? null : LocalDate.parse(expiry.asText());
        // Q2: nobody signed it, so it is unauthorized and not recognised at all
        boolean flagged = hasAnomaly(tx, "UNAUTHORIZED_PASS");
        boolean capped = recorded == null || !recorded.isAfter(t.toLocalDate().plusDays(31));
        // what the over-long pass is worth: a reissue hands it over for free
        // Q2: the unsigned purchase put the card under FRAUD, so a reissue is refused until that is cleared
        post(ADMIN, "/api/cards/" + c.id + "/reissue", Map.of("newCardId", newCardId(),
                "publicKeyBase64", new SimCard("X").publicKeyBase64(), "cardExpiry", today().plusYears(3).toString(),
                "reason", "kiểm thử")).expect(409);
        delete(ADMIN, "/api/blacklist/" + c.id).expect(204);
        JsonNode reissued = post(ADMIN, "/api/cards/" + c.id + "/reissue", Map.of("newCardId", newCardId(),
                "publicKeyBase64", new SimCard("X").publicKeyBase64(), "cardExpiry", today().plusYears(3).toString(),
                "reason", "kiểm thử")).expect(200).body();
        assertTrue(flagged && capped, "claimed " + claimed + ", recorded " + recorded + ", anomaly " + anomaly(tx)
                + ", handed over on reissue: " + reissued.path("transferPass"));
    }

    @Test
    void passPurchaseWithAnUnknownFlagIsNotRecognised() {
        SimCard c = fundedCard("NORMAL", 500_000);
        JsonNode tx = postPass(KIOSK, c.next(BUY_PASS, 280_000, 0, 0, now().minusHours(5), 0x07), "INTERLINE", 0,
                null).expect(200).body();
        assertTrue(hasAnomaly(tx, "UNAUTHORIZED_PASS"), tx.toString()); // Q2: no voucher can match it
        assertEquals("NONE", card(c.id).path("passType").asText());
    }

    // ------------------------------------------------------------------ /sync

    @Test
    void syncCannotSetMoneyCounterPassAdminStatusOrBlacklist() {
        long price = passPrice("SINGLE_ROUTE", FLAT_ROUTE, "NORMAL");
        SimCard c = fundedCard("NORMAL", 300_000);
        LocalDateTime bought = now().minusHours(5);
        signPass(KIOSK, c.id, PASS_SINGLE, FLAT_ROUTE, bought.toLocalDate().plusDays(29), price, bought, null)
                .expect(200); // Q2
        postPass(KIOSK, c.next(BUY_PASS, price, FLAT_ROUTE, 0, bought, PASS_SINGLE), "SINGLE_ROUTE",
                FLAT_ROUTE, bought.toLocalDate().plusDays(29)).expect(200);
        act(c.id, "report-lost").expect(200);
        JsonNode before = card(c.id);

        for (String user : List.of(ADMIN, KIOSK)) {
            Map<String, Object> body = new HashMap<>();
            body.put("state", "ACTIVE");
            body.put("lockReason", "NONE");
            body.put("balance", 9_999_999);
            body.put("lastTxCounter", 0);
            body.put("pendingTransfer", 5_000_000);
            body.put("passType", "INTERLINE");
            body.put("passRoute", 0);
            body.put("passExpiry", "2099-01-01");
            body.put("adminStatus", "NORMAL");
            body.put("status", "ACTIVE");
            body.put("blacklisted", false);
            Res r = put(user, "/api/cards/" + c.id + "/sync", body);
            assertTrue(r.status() == 200 || r.status() == 400, user + " -> " + r.status() + " " + r.raw());
            JsonNode after = card(c.id);
            for (String f : List.of("balance", "lastTxCounter", "pendingTransfer", "passType", "passRoute",
                    "passExpiry", "adminStatus", "status", "blacklisted")) {
                assertEquals(before.path(f), after.path(f), user + " changed " + f);
            }
            assertEquals("LOST", blacklistSource(c.id));
        }
    }

    @Test
    void kioskSyncCannotChangeCategoryOrExpiry() {
        SimCard c = activeCard("NORMAL");
        JsonNode before = card(c.id);
        Map<String, Object> body = new HashMap<>();
        body.put("state", "ACTIVE");
        body.put("lockReason", "NONE");
        body.put("category", "ELDERLY");
        body.put("cardExpiry", "2099-12-31");
        Res r = put(KIOSK, "/api/cards/" + c.id + "/sync", body);
        assertTrue(r.status() == 200 || r.status() == 403, r.raw());
        JsonNode after = card(c.id);
        assertEquals(before.path("category"), after.path("category"));
        assertEquals(before.path("cardExpiry"), after.path("cardExpiry"));
    }

    @Test
    void chipRevokedOrBackToPersonalizedIs409() {
        SimCard c = activeCard();
        sync(KIOSK, c.id, "PERSONALIZED", "NONE").expect(409);
        sync(ADMIN, c.id, "REVOKED", "ADMIN").expect(200);
        sync(ADMIN, c.id, "ACTIVE", "NONE").expect(409);
        sync(KIOSK, c.id, "LOCKED", "PIN").expect(409);
        assertEquals("REVOKED", card(c.id).path("status").asText());
    }

    @Test
    void base64VariantsOfTheSameRecordAreNotDifferentRecords() {
        SimCard c = activeCard();
        Rec r = threeRecords(c, now().minusHours(2)).get(0);
        postRec(TERMINAL, r).expect(200);
        Map<String, Object> mime = new HashMap<>();
        mime.put("rawBase64", Base64.getMimeEncoder().encodeToString(r.raw()));
        mime.put("signatureBase64", b64(r.sig()));
        Res res = post(TERMINAL, "/api/transactions", mime);
        assertTrue(res.status() == 200 || res.status() == 400, res.raw());
        assertEquals(1, txOf(c.id).size());
        assertNull(blacklistEntry(c.id));
    }
}
