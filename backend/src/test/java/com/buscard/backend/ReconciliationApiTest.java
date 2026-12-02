package com.buscard.backend;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.buscard.common.CardConstants;
import com.buscard.common.CardConstants.Category;
import com.buscard.common.CardConstants.TxType;
import com.buscard.common.RsaKeys;
import com.fasterxml.jackson.databind.JsonNode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Test;

class ReconciliationApiTest extends ApiTestSupport {

    private final LocalDateTime when = LocalDateTime.now().minusHours(2);

    private String anomaly(Card c, long counter) throws Exception {
        for (JsonNode t : get(ADMIN, "/api/transactions/card/" + c.id()).expect(200).body()) {
            if (t.path("txCounter").asLong() == counter) {
                return t.path("anomaly").isNull() ? null : t.path("anomaly").asText();
            }
        }
        throw new AssertionError("no tx " + counter);
    }

    private Reply tap(Card c, long counter, long amount, long balanceAfter) throws Exception {
        return tx(c, counter, TxType.TAP_IN, amount, balanceAfter, 1, 101, when, 0);
    }

    @Test
    void resendingTheSameRecordReturnsTheStoredOne() throws Exception {
        Card c = activeCard();
        authorizeTopUp(c, 50_000, when);
        Map<String, Object> body = signed(c, raw(c, 1, TxType.TOP_UP, 50_000, 50_000, 0, 0, when, 0));
        long id = post(KIOSK, "/api/transactions", body).expect(200).num("id");
        tap(c, 2, 7_000, 43_000).expect(200);
        assertEquals(id, post(TERMINAL, "/api/transactions", body).expect(200).num("id"));
        assertEquals(43_000, card(c.id()).num("balance"));
        assertEquals(2, card(c.id()).num("lastTxCounter"));
        assertEquals(2, get(ADMIN, "/api/transactions/card/" + c.id()).body().size());
        assertNull(blacklistEntry(c.id()));
    }

    @Test
    void sameCounterWithDifferentSignedContentIsFraudAndSurvivesThe409() throws Exception {
        Card c = activeCard();
        topUp(c, 1, 50_000, 50_000).expect(200);
        topUp(c, 1, 90_000, 90_000).expect(409);
        assertEquals("FRAUD", blacklistEntry(c.id()).path("source").asText());
        JsonNode log = audit("FRAUD_DETECTED", c.id());
        assertNotNull(log);
        assertFalse(log.path("success").asBoolean());
        assertEquals(50_000, card(c.id()).num("balance"));
        assertEquals(1, get(ADMIN, "/api/transactions/card/" + c.id()).body().size());
        // the stored record can still be resent, the conflicting one still not
        assertNull(postTopUp(c, 1, 50_000, 50_000).expect(200).text("anomaly"));
        postTopUp(c, 1, 90_000, 90_000).expect(409);
    }

    @Test
    void conflictingRecordWithoutValidSignatureIs403AndDoesNotBanTheCard() throws Exception {
        Card c = activeCard();
        topUp(c, 1, 50_000, 50_000).expect(200);
        Card forger = new Card(c.id(), RsaKeys.generate1024(), 0);
        postTopUp(forger, 1, 90_000, 90_000).expect(403);
        postTopUp(forger, 2, 90_000, 140_000).expect(403);
        assertNull(blacklistEntry(c.id()));
        assertEquals(50_000, card(c.id()).num("balance"));
        assertNotNull(audit("TX_BAD_SIGNATURE", c.id()));
        // a valid record whose bytes are altered in transit
        byte[] raw = raw(c, 2, TxType.TOP_UP, 10_000, 60_000, 0, 0, when, 0);
        Map<String, Object> body = signed(c, raw);
        raw[24] ^= 1;
        body.put("rawBase64", java.util.Base64.getEncoder().encodeToString(raw));
        post(KIOSK, "/api/transactions", body).expect(403);
    }

    @Test
    void unknownCardAndMalformedRecords() throws Exception {
        Card c = activeCard();
        postTopUp(new Card("UNKNOWN1", RsaKeys.generate1024(), 0), 1, 1_000, 1_000).expect(404);
        byte[] raw = raw(c, 1, TxType.TOP_UP, 10_000, 10_000, 0, 0, when, 0);
        byte[] badType = raw.clone();
        badType[20] = 9;
        post(KIOSK, "/api/transactions", signed(c, badType)).expect(400);
        byte[] badMonth = raw.clone();
        badMonth[35] = 13;
        post(KIOSK, "/api/transactions", signed(c, badMonth)).expect(400);
        byte[] noDate = raw.clone();
        noDate[33] = 0;
        noDate[34] = 0;
        post(KIOSK, "/api/transactions", signed(c, noDate)).expect(400);
        byte[] zeroCounter = raw.clone();
        zeroCounter[19] = 0;
        post(KIOSK, "/api/transactions", signed(c, zeroCounter)).expect(400);
        post(KIOSK, "/api/transactions", Map.of("rawBase64", "AAAA", "signatureBase64", "AAAA")).expect(400);
        post(KIOSK, "/api/transactions", Map.of("rawBase64", "***", "signatureBase64", "AAAA")).expect(400);
        post(KIOSK, "/api/transactions", Map.of()).expect(400);
    }

    @Test
    void lateRecordsAreAcceptedWithoutLoweringBalanceOrCounterAndClearTheGap() throws Exception {
        Card c = activeCard();
        topUp(c, 1, 50_000, 50_000).expect(200);
        assertEquals("COUNTER_GAP", tap(c, 4, 7_000, 29_000).expect(200).text("anomaly"));
        assertEquals(29_000, card(c.id()).num("balance"));

        assertNull(tap(c, 2, 7_000, 43_000).expect(200).text("anomaly"));
        assertEquals(29_000, card(c.id()).num("balance"));
        assertEquals(4, card(c.id()).num("lastTxCounter"));
        assertEquals("COUNTER_GAP", anomaly(c, 4), "counter 3 is still missing");

        assertNull(tap(c, 3, 7_000, 36_000).expect(200).text("anomaly"));
        assertNull(anomaly(c, 4));
        assertEquals(29_000, card(c.id()).num("balance"));
        assertNull(blacklistEntry(c.id()));
    }

    @Test
    void firstRecordNotNumberOneIsAGap() throws Exception {
        Card c = activeCard();
        assertEquals("COUNTER_GAP", tap(c, 2, 7_000, 43_000).expect(200).text("anomaly"));
        assertNull(topUp(c, 1, 50_000, 50_000).expect(200).text("anomaly"));
        assertNull(anomaly(c, 2));
    }

    @Test
    void balanceMismatchWithPreviousRecordBansTheCard() throws Exception {
        Card c = activeCard();
        topUp(c, 1, 50_000, 50_000).expect(200);
        assertEquals("BALANCE_MISMATCH", tap(c, 2, 7_000, 50_000).expect(200).text("anomaly"));
        assertEquals("FRAUD", blacklistEntry(c.id()).path("source").asText());
        assertTrue(card(c.id()).at("blacklisted").asBoolean());
        assertEquals("BLACKLISTED_CARD", tap(c, 3, 7_000, 43_000).expect(200).text("anomaly"));
        signTopUp(KIOSK, c.id(), 10_000).expect(409);
    }

    @Test
    void firstRecordMustStartFromZero() throws Exception {
        Card c = activeCard();
        assertEquals("BALANCE_MISMATCH", topUp(c, 1, 50_000, 60_000).expect(200).text("anomaly"));
        assertEquals("FRAUD", blacklistEntry(c.id()).path("source").asText());
    }

    @Test
    void lateRecordThatContradictsTheNextOneIsDetected() throws Exception {
        Card c = activeCard();
        topUp(c, 1, 50_000, 50_000).expect(200);
        assertEquals("COUNTER_GAP", tap(c, 3, 7_000, 40_000).expect(200).text("anomaly"));
        assertNull(blacklistEntry(c.id()));
        assertEquals("BALANCE_MISMATCH", tap(c, 2, 7_000, 43_000).expect(200).text("anomaly"));
        assertEquals("BALANCE_MISMATCH", anomaly(c, 3));
        assertEquals("FRAUD", blacklistEntry(c.id()).path("source").asText());
    }

    @Test
    void blacklistedAndFutureRecordsAreKeptButFlagged() throws Exception {
        Card c = activeCard();
        topUp(c, 1, 50_000, 50_000).expect(200);
        action(c.id(), "report-lost").expect(200);
        Reply r = tx(c, 2, TxType.TAP_IN, 7_000, 43_000, 1, 101, LocalDateTime.now().plusDays(1), 0).expect(200);
        assertEquals("BLACKLISTED_CARD,FUTURE_TIME", r.text("anomaly"));
        assertEquals(43_000, card(c.id()).num("balance"));
        assertEquals("LOST", blacklistEntry(c.id()).path("source").asText());

        Card onTime = activeCard();
        LocalDateTime now = LocalDateTime.now();
        authorizeTopUp(onTime, 5_000, now);
        assertNull(tx(onTime, 1, TxType.TOP_UP, 5_000, 5_000, 0, 0, now, 0).expect(200).text("anomaly"));
    }

    @Test
    void passFollowsTheSignedRecordNotTheClientClaim() throws Exception {
        Card c = activeCard();
        topUp(c, 1, 500_000, 500_000).expect(200);
        LocalDate expiry = when.toLocalDate().plusDays(30);
        signPass(KIOSK, c, 1, 1, expiry, 140_000, when, null).expect(200);
        Map<String, Object> body = signed(c, raw(c, 2, TxType.BUY_PASS, 140_000, 360_000, 1, 0, when, 1));
        body.put("passType", "INTERLINE");
        body.put("passRoute", 86);
        body.put("passExpiry", expiry.toString());
        assertNull(post(KIOSK, "/api/transactions", body).expect(200).text("anomaly"));
        Reply r = card(c.id());
        assertEquals("SINGLE_ROUTE", r.text("passType"));
        assertEquals(1, r.num("passRoute"));
        assertEquals(expiry.toString(), r.text("passExpiry"));

        // renewing the same pass extends it
        signPass(KIOSK, c, 1, 1, expiry.plusDays(30), 140_000, when.plusMinutes(1), null).expect(200);
        Map<String, Object> renewal = signed(c, raw(c, 3, TxType.BUY_PASS, 140_000, 220_000, 1, 0,
                when.plusMinutes(1), 1));
        renewal.put("passExpiry", expiry.plusDays(30).toString());
        assertNull(post(KIOSK, "/api/transactions", renewal).expect(200).text("anomaly"));
        assertEquals(expiry.plusDays(30).toString(), card(c.id()).text("passExpiry"));
        // claiming a year for one month's price: Q2, the issuer will not sign it, so the record is unauthorized
        signPass(KIOSK, c, 1, 1, expiry.plusYears(1), 140_000, PASS_TIME, null).expect(409);
        assertEquals("UNAUTHORIZED_PASS",
                postPass(c, 4, 1, 1, 140_000, 80_000, expiry.plusYears(1)).expect(200).text("anomaly"));
        assertTrue(LocalDate.parse(card(c.id()).text("passExpiry")).isBefore(expiry.plusDays(62)));
    }

    @Test
    void underpaidPassIsFlaggedAndNotRecognised() throws Exception {
        Card student = activeCard(Category.STUDENT);
        topUp(student, 1, 300_000, 300_000).expect(200);
        LocalDate expiry = PASS_TIME.toLocalDate().plusDays(30);
        assertNull(buyPass(student, 2, 2, 0, 140_000, 160_000, expiry).expect(200).text("anomaly"));
        assertEquals("INTERLINE", card(student.id()).text("passType"));

        // Q2: the issuer signs only the backend price, so an underpaid purchase is unauthorized, and banned
        Card c = activeCard();
        topUp(c, 1, 300_000, 300_000).expect(200);
        signPass(KIOSK, c, 2, 0, expiry, 140_000, PASS_TIME, null).expect(409);
        signPass(KIOSK, c, 1, 1, expiry, 0, PASS_TIME, null).expect(409);
        signPass(KIOSK, c, 1, 64_000, expiry, 150_000, PASS_TIME, null).expect(404);
        assertEquals("UNAUTHORIZED_PASS", postPass(c, 2, 2, 0, 140_000, 160_000, expiry).expect(200).text("anomaly"));
        assertTrue(postPass(c, 3, 1, 1, 0, 160_000, expiry).expect(200).text("anomaly").contains("UNAUTHORIZED_PASS"));
        assertTrue(postPass(c, 4, 1, 64_000, 150_000, 10_000, expiry).expect(200).text("anomaly")
                .contains("UNAUTHORIZED_PASS"));
        assertEquals("NONE", card(c.id()).text("passType"));
        assertEquals(10_000, card(c.id()).num("balance"));
        assertEquals("FRAUD", blacklistEntry(c.id()).path("source").asText());
    }

    /** Q2: pass purchases are issuer-signed, so the signed expiry holds whatever the order of delivery. */
    @Test
    void passBoughtWhileAnEarlierRecordIsMissingKeepsTheSignedExpiry() throws Exception {
        Card c = activeCard();
        topUp(c, 1, 600_000, 600_000).expect(200);
        LocalDate day = when.toLocalDate();
        signPass(KIOSK, c, 1, 1, day.plusDays(30), 140_000, when, null).expect(200);
        assertEquals("COUNTER_GAP", buyPassAt(c, 3, 140_000, 453_000, day.plusYears(10)).text("anomaly"));
        assertEquals(day.plusDays(30).toString(), card(c.id()).text("passExpiry"));
        tap(c, 2, 7_000, 593_000).expect(200);
        assertNull(anomaly(c, 3));
        assertEquals(day.plusDays(30).toString(), card(c.id()).text("passExpiry"));

        // a ten-year claim nobody signed behind a withheld tap is never recognised
        Card d = activeCard();
        topUp(d, 1, 600_000, 600_000).expect(200);
        assertEquals("COUNTER_GAP,UNAUTHORIZED_PASS", buyPassAt(d, 3, 140_000, 453_000, day.plusYears(10))
                .text("anomaly"));
        assertEquals("NONE", card(d.id()).text("passType"));
        tap(d, 2, 7_000, 593_000).expect(200);
        assertEquals("UNAUTHORIZED_PASS", anomaly(d, 3));
        assertEquals("NONE", card(d.id()).text("passType"));
    }

    private Reply buyPassAt(Card c, long counter, long price, long balanceAfter, LocalDate claim) throws Exception {
        Map<String, Object> body = signed(c, raw(c, counter, TxType.BUY_PASS, price, balanceAfter, 1, 0, when, 1));
        body.put("passExpiry", claim.toString());
        return post(KIOSK, "/api/transactions", body).expect(200);
    }

    @Test
    void latePassPurchaseDoesNotOverrideANewerOne() throws Exception {
        Card c = activeCard();
        topUp(c, 1, 500_000, 500_000).expect(200);
        LocalDate expiry = PASS_TIME.toLocalDate().plusDays(30);
        buyPass(c, 3, 2, 0, 280_000, 80_000, expiry).expect(200);
        buyPass(c, 2, 1, 1, 140_000, 360_000, expiry).expect(200);
        assertEquals("INTERLINE", card(c.id()).text("passType"));
        assertNull(blacklistEntry(c.id()));
    }

    @Test
    void searchFiltersAndPaging() throws Exception {
        Card c = activeCard();
        topUp(c, 1, 50_000, 50_000).expect(200);
        tap(c, 2, 7_000, 43_000).expect(200);
        tap(c, 4, 7_000, 29_000).expect(200);
        String q = "/api/transactions?cardId=" + c.id();
        assertEquals(3, get(ADMIN, q).expect(200).num("total"));
        assertEquals(1, get(ADMIN, q + "&type=TOP_UP").num("total"));
        assertEquals(1, get(ADMIN, q + "&anomaly=true").num("total"));
        assertEquals(0, get(ADMIN, q + "&from=2000-01-01&to=2000-12-31").num("total"));
        Reply page = get(ADMIN, q + "&page=1&size=2").expect(200);
        assertEquals(3, page.num("total"));
        assertEquals(1, page.at("items").size());
        get(ADMIN, q + "&from=2026-02-01&to=2026-01-01").expect(400);
        get(ADMIN, q + "&from=xx").expect(400);
    }

    /** Offline terminals flush the same shuffled queue concurrently. */
    @Test
    void concurrentOutOfOrderPostsAndResendsStayConsistent() throws Exception {
        Card c = activeCard();
        int n = 24;
        List<Map<String, Object>> bodies = new ArrayList<>();
        authorizeTopUp(c, 500_000, when);
        bodies.add(signed(c, raw(c, 1, TxType.TOP_UP, 500_000, 500_000, 0, 0, when, 0)));
        for (int i = 2; i <= n; i++) {
            bodies.add(signed(c, raw(c, i, TxType.TAP_IN, 7_000, 500_000 - 7_000L * (i - 1), 1, 101, when, 0)));
        }
        List<Map<String, Object>> queue = new ArrayList<>(bodies);
        queue.addAll(bodies);
        Collections.shuffle(queue, new Random(42));
        token(TERMINAL);
        ExecutorService pool = Executors.newFixedThreadPool(8);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<Integer>> results = new ArrayList<>();
        for (Map<String, Object> b : queue) {
            results.add(pool.submit(() -> {
                start.await();
                return post(TERMINAL, "/api/transactions", b).status();
            }));
        }
        start.countDown();
        for (Future<Integer> f : results) {
            assertEquals(200, f.get());
        }
        pool.shutdown();
        Reply r = card(c.id());
        assertEquals(500_000 - 7_000L * (n - 1), r.num("balance"));
        assertEquals(n, r.num("lastTxCounter"));
        assertNull(blacklistEntry(c.id()));
        JsonNode all = get(ADMIN, "/api/transactions/card/" + c.id()).body();
        assertEquals(n, all.size());
        for (JsonNode t : all) {
            assertTrue(t.path("anomaly").isNull(), t.toString());
        }
        assertEquals(n - 1, get(ADMIN, "/api/trips?cardId=" + c.id()).num("total"));
    }

    // ------------------------------------------------------------------ top-up vouchers

    private Reply topUpAt(Card c, long counter, long amount, long balanceAfter, LocalDateTime time) throws Exception {
        return tx(c, counter, TxType.TOP_UP, amount, balanceAfter, 0, 0, time, 0);
    }

    private void assertUnauthorized(Card c, Reply r) throws Exception {
        assertEquals("UNAUTHORIZED_TOP_UP", r.expect(200).text("anomaly"));
        assertEquals("FRAUD", blacklistEntry(c.id()).path("source").asText());
        assertNotNull(audit("FRAUD_DETECTED", c.id()));
        signTopUp(KIOSK, c.id(), 10_000).expect(409);
    }

    @Test
    void topUpNobodySignedIsUnauthorized() throws Exception {
        Card c = activeCard();
        long before = get(ADMIN, "/api/reports/summary").num("topUpTotal");
        assertUnauthorized(c, postTopUp(c, 1, 50_000, 50_000));
        assertEquals(50_000, card(c.id()).num("balance"), "the chip balance is still what the chip says");
        assertEquals(before, get(ADMIN, "/api/reports/summary").num("topUpTotal"), "not money paid in");
        // resending the flagged record returns it unchanged
        assertEquals("UNAUTHORIZED_TOP_UP", postTopUp(c, 1, 50_000, 50_000).expect(200).text("anomaly"));
        // an old date does not help a card issued after the upgrade
        Card backdated = activeCard();
        assertUnauthorized(backdated, topUpAt(backdated, 1, 50_000, 50_000, LocalDateTime.of(2020, 1, 1, 0, 0)));
    }

    @Test
    void voucherMustMatchCardAmountAndTime() throws Exception {
        Card amount = activeCard();
        authorizeTopUp(amount, 50_000, when);
        assertUnauthorized(amount, topUpAt(amount, 1, 50_001, 50_001, when));

        Card time = activeCard();
        authorizeTopUp(time, 50_000, when);
        assertUnauthorized(time, topUpAt(time, 1, 50_000, 50_000, when.plusMinutes(1)));

        Card owner = activeCard();
        authorizeTopUp(owner, 50_000, when);
        Card other = activeCard();
        assertUnauthorized(other, topUpAt(other, 1, 50_000, 50_000, when));
        assertNull(topUpAt(owner, 1, 50_000, 50_000, when).expect(200).text("anomaly"));
    }

    @Test
    void eachVoucherIsUsedOnceEvenWhenRecordsArriveOutOfOrder() throws Exception {
        Card c = activeCard();
        authorizeTopUp(c, 10_000, when);
        authorizeTopUp(c, 10_000, when);
        assertEquals("COUNTER_GAP", topUpAt(c, 2, 10_000, 20_000, when).expect(200).text("anomaly"));
        assertNull(topUpAt(c, 1, 10_000, 10_000, when).expect(200).text("anomaly"));
        assertNull(topUpAt(c, 2, 10_000, 20_000, when).expect(200).text("anomaly")); // resend
        assertNull(blacklistEntry(c.id()));
        assertUnauthorized(c, topUpAt(c, 3, 10_000, 30_000, when));
    }

    @Test
    void refusedSignaturesLeaveNoVoucher() throws Exception {
        Card c = newCard(Category.NORMAL);
        signTopUp(KIOSK, c.id(), 50_000).expect(409); // not active
        signTopUp(TERMINAL, c.id(), 50_000).expect(403);
        byte[] impossibleDate = topUpPayload(50_000);
        impossibleDate[6] = 13;
        activate(c.id());
        sign(KIOSK, c.id(), CardConstants.INS_TOP_UP, impossibleDate, null).expect(400);
        impossibleDate[4] = 0;
        impossibleDate[5] = 0;
        sign(KIOSK, c.id(), CardConstants.INS_TOP_UP, impossibleDate, null).expect(400);
        assertUnauthorized(c, postTopUp(c, 1, 50_000, 50_000));
    }

    /** Signing, posting and resending race on one card; every record has exactly one voucher. */
    @Test
    void concurrentSigningAndPostingUsesEachVoucherOnce() throws Exception {
        Card c = activeCard();
        int n = 12;
        token(KIOSK);
        token(TERMINAL);
        ExecutorService pool = Executors.newFixedThreadPool(8);
        List<Future<Integer>> results = new ArrayList<>();
        for (int i = 1; i <= n; i++) {
            int counter = i;
            results.add(pool.submit(() -> {
                authorizeTopUp(c, 10_000, when); // identical amount and minute on purpose
                topUpAt(c, counter, 10_000, 10_000L * counter, when).expect(200);
                return topUpAt(c, counter, 10_000, 10_000L * counter, when).status();
            }));
        }
        for (Future<Integer> f : results) {
            assertEquals(200, f.get());
        }
        pool.shutdown();
        for (JsonNode t : get(ADMIN, "/api/transactions/card/" + c.id()).body()) {
            assertTrue(t.path("anomaly").isNull(), t.toString());
        }
        assertNull(blacklistEntry(c.id()));
        assertEquals(10_000L * n, card(c.id()).num("balance"));
        assertUnauthorized(c, topUpAt(c, n + 1, 10_000, 10_000L * (n + 1), when));
    }

    /** One voucher, many records: whatever the interleaving, exactly one is accepted. */
    @Test
    void concurrentPostsCannotShareAVoucher() throws Exception {
        Card c = activeCard();
        authorizeTopUp(c, 10_000, when);
        token(TERMINAL);
        ExecutorService pool = Executors.newFixedThreadPool(6);
        List<Future<Reply>> results = new ArrayList<>();
        for (int i = 1; i <= 6; i++) {
            int counter = i;
            results.add(pool.submit(() -> topUpAt(c, counter, 10_000, 10_000L * counter, when)));
        }
        int unauthorized = 0;
        for (Future<Reply> f : results) {
            String a = f.get().expect(200).text("anomaly");
            unauthorized += a != null && a.contains("UNAUTHORIZED_TOP_UP") ? 1 : 0;
        }
        pool.shutdown();
        assertEquals(5, unauthorized);
        assertEquals("FRAUD", blacklistEntry(c.id()).path("source").asText());
    }

    @Test
    void concurrentConflictingRecordsKeepExactlyOne() throws Exception {
        Card c = activeCard();
        token(TERMINAL);
        for (int i = 1; i <= 6; i++) {
            authorizeTopUp(c, i * 10_000L, RECENT);
        }
        ExecutorService pool = Executors.newFixedThreadPool(6);
        List<Future<Integer>> results = new ArrayList<>();
        for (int i = 1; i <= 6; i++) {
            long amount = i * 10_000L;
            results.add(pool.submit(() -> postTopUp(c, 1, amount, amount).status()));
        }
        int accepted = 0;
        for (Future<Integer> f : results) {
            int status = f.get();
            assertTrue(status == 200 || status == 409, "status " + status);
            accepted += status == 200 ? 1 : 0;
        }
        pool.shutdown();
        assertEquals(1, accepted);
        assertEquals("FRAUD", blacklistEntry(c.id()).path("source").asText());
    }
}
