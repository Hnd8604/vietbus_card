package com.buscard.backend.spec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * docs/API.md cấp lại thẻ: thẻ cũ thành REPLACED và vào danh sách đen; thẻ mới được nợ số dư đã đối soát của thẻ cũ
 * dưới dạng {@code pendingTransfer}, trả trên chip bằng một TOP_UP có chữ ký bên phát hành với mục đích TRANSFER, đúng một lần.
 * Vé tháng còn hạn được chuyển dưới dạng {@code transferPass} và nhận một lần bằng một BUY_PASS miễn phí khớp chính xác với nó.
 */
class ReissueTransferSpecTest extends SpecSupport {

    private Map<String, Object> reissueBody(SimCard fresh) {
        Map<String, Object> m = new HashMap<>();
        m.put("newCardId", fresh.id);
        m.put("publicKeyBase64", fresh.publicKeyBase64());
        m.put("cardExpiry", today().plusYears(3).toString());
        m.put("reason", "mất thẻ");
        return m;
    }

    private Res reissue(SimCard old, SimCard fresh) {
        return post(ADMIN, "/api/cards/" + old.id + "/reissue", reissueBody(fresh));
    }

    /** Thẻ đang hoạt động có số dư đã đối soát là {@code amount}. */
    private SimCard cardWithBalance(String category, long amount, LocalDateTime t) {
        SimCard c = activeCard(category);
        topUp(c, amount, t).expect(200);
        return c;
    }

    private Res signTransfer(String user, SimCard c, long amount, LocalDateTime t) {
        return sign(user, c.id, INS_TOP_UP, topUpPayload(amount, t), "TRANSFER");
    }

    @Test
    void reissueReplacesTheOldCardAndOwesItsReconciledBalance() {
        LocalDateTime t = now().minusHours(3);
        SimCard old = cardWithBalance("STUDENT", 120_000, t);
        postRec(TERMINAL, old.next(TAP_IN, 3_500, FLAT_ROUTE, 101, t.plusMinutes(5), 0)).expect(200);
        JsonNode oldBefore = card(old.id);
        SimCard fresh = new SimCard(newCardId());
        JsonNode created = reissue(old, fresh).expect(200).body();

        assertEquals(fresh.id, created.path("cardId").asText());
        assertEquals(116_500, created.path("pendingTransfer").asLong());
        assertEquals(0, created.path("balance").asLong(), "money only arrives with a signed record");
        assertEquals(0, created.path("lastTxCounter").asLong());
        assertEquals("STUDENT", created.path("category").asText());
        assertEquals(oldBefore.path("passengerId"), created.path("passengerId"));
        assertEquals(old.id, created.path("replaces").asText());
        assertTrue(created.path("transferPass").isNull(), created.toString());

        JsonNode oldAfter = card(old.id);
        assertEquals("REPLACED", oldAfter.path("adminStatus").asText());
        assertEquals("REPLACED", oldAfter.path("status").asText());
        assertEquals(fresh.id, oldAfter.path("replacedBy").asText());
        assertEquals(0, oldAfter.path("pendingTransfer").asLong());
        assertEquals("REPLACED", blacklistSource(old.id));
        assertTrue(oldAfter.path("blacklisted").asBoolean());
        // thẻ đã bị thay thế không bao giờ cấp lại hay thay đổi được nữa
        reissue(old, new SimCard(newCardId())).expect(409);
    }

    @Test
    void transferMustBeSignedByAdminForExactlyTheOwedAmount() {
        LocalDateTime t = now().minusHours(3);
        SimCard old = cardWithBalance("NORMAL", 64_000, t);
        SimCard fresh = new SimCard(newCardId());
        reissue(old, fresh).expect(200);
        activate(fresh.id);
        LocalDateTime tt = now().minusHours(1);
        signTransfer(KIOSK, fresh, 64_000, tt).expect(403);
        signTransfer(TERMINAL, fresh, 64_000, tt).expect(403);
        signTransfer(ADMIN, fresh, 63_999, tt).expect(409);
        signTransfer(ADMIN, fresh, 64_001, tt).expect(409);
        signTransfer(ADMIN, old, 64_000, tt).expect(409);
        signTransfer(ADMIN, fresh, 64_000, tt).expect(200);
        JsonNode tx = postRec(KIOSK, fresh.next(TOP_UP, 64_000, 0, 0, tt, 0)).expect(200).body();
        assertNull(anomaly(tx), tx.toString());
        JsonNode j = card(fresh.id);
        assertEquals(0, j.path("pendingTransfer").asLong());
        assertEquals(64_000, j.path("balance").asLong());
        assertNull(blacklistEntry(fresh.id));
        // không còn gì để chuyển
        signTransfer(ADMIN, fresh, 64_000, tt.plusMinutes(1)).expect(409);
    }

    @Test
    void transferOverTheTopUpLimitIsStillAllowed() {
        LocalDateTime t = now().minusHours(4);
        SimCard old = activeCard();
        topUp(old, 5_000_000, t).expect(200);
        topUp(old, 1_000_000, t.plusMinutes(1)).expect(200);
        SimCard fresh = new SimCard(newCardId());
        assertEquals(6_000_000, reissue(old, fresh).expect(200).num("pendingTransfer"));
        activate(fresh.id);
        signTransfer(ADMIN, fresh, 6_000_000, now().minusMinutes(30)).expect(200);
    }

    @Test
    void transferIsNotACountedTopUpAndAnOrdinaryTopUpOfTheSameAmountIsNotATransfer() {
        LocalDateTime t = LocalDateTime.of(2024, 3, 1, 9, 0);
        SimCard old = cardWithBalance("NORMAL", 45_000, t);
        SimCard fresh = new SimCard(newCardId());
        reissue(old, fresh).expect(200);
        activate(fresh.id);
        // nạp tiền bình thường cùng số tiền trước
        topUp(fresh, 45_000, t.plusDays(1)).expect(200);
        assertEquals(45_000, card(fresh.id).path("pendingTransfer").asLong(), "decided by voucher, not amount");
        signTransfer(ADMIN, fresh, 45_000, t.plusDays(1).plusMinutes(5)).expect(200);
        postRec(KIOSK, fresh.next(TOP_UP, 45_000, 0, 0, t.plusDays(1).plusMinutes(5), 0)).expect(200);
        assertEquals(0, card(fresh.id).path("pendingTransfer").asLong());
        assertEquals(90_000, card(fresh.id).path("balance").asLong());
        JsonNode s = get(ADMIN, "/api/reports/summary?from=2024-03-01&to=2024-03-02").expect(200).body();
        assertEquals(90_000, s.path("topUpTotal").asLong(), "45k on the old card + 45k paid on the new one: " + s);
    }

    @Test
    void secondTransferRunOnTheChipIsUnauthorizedWhicheverArrivesFirst() {
        LocalDateTime t = now().minusHours(3);
        SimCard old = cardWithBalance("NORMAL", 30_000, t);
        SimCard fresh = new SimCard(newCardId());
        reissue(old, fresh).expect(200);
        activate(fresh.id);
        LocalDateTime a = now().minusMinutes(50);
        LocalDateTime b = now().minusMinutes(49);
        // bị gián đoạn một lần, ký lại: cả hai chữ ký đều đã được chạy trên chip
        signTransfer(ADMIN, fresh, 30_000, a).expect(200);
        signTransfer(ADMIN, fresh, 30_000, b).expect(200);
        Rec first = fresh.next(TOP_UP, 30_000, 0, 0, a, 0);
        Rec second = fresh.next(TOP_UP, 30_000, 0, 0, b, 0);
        postRec(KIOSK, second).expect(200);
        postRec(KIOSK, first).expect(200);
        long unauthorized = txOf(fresh.id).stream().filter(x -> hasAnomaly(x, "UNAUTHORIZED_TOP_UP")).count();
        assertEquals(1, unauthorized, "only one transfer may be honoured");
        assertEquals("FRAUD", blacklistSource(fresh.id));
        assertEquals(0, card(fresh.id).path("pendingTransfer").asLong());
    }

    @Test
    void concurrentTransferRecordsHonourExactlyOne() throws Exception {
        LocalDateTime t = now().minusHours(3);
        SimCard old = cardWithBalance("NORMAL", 25_000, t);
        SimCard fresh = new SimCard(newCardId());
        reissue(old, fresh).expect(200);
        activate(fresh.id);
        LocalDateTime a = now().minusMinutes(40);
        LocalDateTime b = now().minusMinutes(39);
        signTransfer(ADMIN, fresh, 25_000, a).expect(200);
        signTransfer(ADMIN, fresh, 25_000, b).expect(200);
        List<Rec> recs = List.of(fresh.next(TOP_UP, 25_000, 0, 0, a, 0), fresh.next(TOP_UP, 25_000, 0, 0, b, 0));
        concurrently(2, i -> () -> postRec(KIOSK, recs.get(i))).forEach(r -> r.expect(200));
        long unauthorized = txOf(fresh.id).stream().filter(x -> hasAnomaly(x, "UNAUTHORIZED_TOP_UP")).count();
        assertEquals(1, unauthorized);
    }

    @Test
    void reissuingAgainBeforeTheTransferArrivedMovesTheDebtOnceAndVoidsOldVouchers() {
        LocalDateTime t = now().minusHours(5);
        SimCard a = cardWithBalance("NORMAL", 70_000, t);
        SimCard b = new SimCard(newCardId());
        reissue(a, b).expect(200);
        activate(b.id);
        LocalDateTime tb = now().minusHours(2);
        signTransfer(ADMIN, b, 70_000, tb).expect(200);
        Rec bTransfer = b.next(TOP_UP, 70_000, 0, 0, tb, 0); // đã chạy trên chip, chưa gửi lên

        SimCard c = new SimCard(newCardId());
        JsonNode cj = reissue(b, c).expect(200).body();
        assertEquals(70_000, cj.path("pendingTransfer").asLong(), "the debt moves on, it is not doubled");
        assertEquals(0, card(b.id).path("pendingTransfer").asLong());

        // bản ghi chuyển của b đến muộn: phiếu của nó đã bị hủy bởi lần cấp lại thứ hai
        JsonNode late = postRec(KIOSK, bTransfer).expect(200).body();
        assertTrue(hasAnomaly(late, "UNAUTHORIZED_TOP_UP"), late.toString());
        assertEquals(70_000, card(c.id).path("pendingTransfer").asLong(), "c is still owed exactly once");

        activate(c.id);
        LocalDateTime tc = now().minusHours(1);
        signTransfer(ADMIN, c, 70_000, tc).expect(200);
        assertNull(anomaly(postRec(KIOSK, c.next(TOP_UP, 70_000, 0, 0, tc, 0)).expect(200).body()));
        assertEquals(0, card(c.id).path("pendingTransfer").asLong());
    }

    @Test
    void reissueChainOwesWhatTheMiddleCardReallyHas() {
        LocalDateTime t = now().minusHours(6);
        SimCard a = cardWithBalance("NORMAL", 50_000, t);
        SimCard b = new SimCard(newCardId());
        reissue(a, b).expect(200);
        activate(b.id);
        LocalDateTime tb = now().minusHours(3);
        signTransfer(ADMIN, b, 50_000, tb).expect(200);
        postRec(KIOSK, b.next(TOP_UP, 50_000, 0, 0, tb, 0)).expect(200);
        postRec(TERMINAL, b.next(TAP_IN, 7_000, FLAT_ROUTE, 101, tb.plusMinutes(10), 0)).expect(200);
        SimCard c = new SimCard(newCardId());
        JsonNode cj = reissue(b, c).expect(200).body();
        assertEquals(43_000, cj.path("pendingTransfer").asLong());
        assertEquals(b.id, cj.path("replaces").asText());
        assertEquals(c.id, card(b.id).path("replacedBy").asText());
        assertEquals(b.id, card(a.id).path("replacedBy").asText());
        reissue(a, new SimCard(newCardId())).expect(409);
    }

    @Test
    void concurrentReissuesOfOneCardCreateOneDebt() throws Exception {
        LocalDateTime t = now().minusHours(3);
        SimCard old = cardWithBalance("NORMAL", 90_000, t);
        List<SimCard> fresh = List.of(new SimCard(newCardId()), new SimCard(newCardId()), new SimCard(newCardId()));
        List<Res> results = concurrently(3, i -> () -> reissue(old, fresh.get(i)));
        long ok = results.stream().filter(r -> r.status() == 200).count();
        assertEquals(1, ok, "exactly one reissue wins: " + results);
        results.stream().filter(r -> r.status() != 200).forEach(r -> r.expect(409));
        long owed = 0;
        for (SimCard f : fresh) {
            Res r = get(ADMIN, "/api/cards/" + f.id);
            if (r.status() == 200) {
                owed += r.num("pendingTransfer");
            } else {
                r.expect(404);
            }
        }
        assertEquals(90_000, owed);
    }

    @Test
    void failedReissueLeavesTheOldCardUntouched() {
        LocalDateTime t = now().minusHours(3);
        SimCard old = cardWithBalance("NORMAL", 33_000, t);
        SimCard taken = activeCard();
        JsonNode before = card(old.id);

        Map<String, Object> dupId = reissueBody(new SimCard(taken.id));
        post(ADMIN, "/api/cards/" + old.id + "/reissue", dupId).expect(409);
        Map<String, Object> dupKey = reissueBody(new SimCard(newCardId(), taken.keys));
        post(ADMIN, "/api/cards/" + old.id + "/reissue", dupKey).expect(409);
        Map<String, Object> ownKey = reissueBody(new SimCard(newCardId(), old.keys));
        post(ADMIN, "/api/cards/" + old.id + "/reissue", ownKey).expect(409);
        Map<String, Object> badKey = reissueBody(new SimCard(newCardId()));
        badKey.put("publicKeyBase64", "AAAA");
        post(ADMIN, "/api/cards/" + old.id + "/reissue", badKey).expect(400);

        JsonNode after = card(old.id);
        for (String f : List.of("status", "adminStatus", "balance", "pendingTransfer", "replacedBy", "blacklisted")) {
            assertEquals(before.path(f), after.path(f), f);
        }
        assertNull(blacklistEntry(old.id));
    }

    @Test
    void reissueNeedsAPassengerAndNoFraudCase() {
        SimCard anon = anonymousCard();
        activate(anon.id);
        reissue(anon, new SimCard(newCardId())).expect(409);
        assertEquals("ACTIVE", card(anon.id).path("status").asText());

        SimCard cheat = activeCard();
        postRec(TERMINAL, cheat.next(TOP_UP, 10_000, 0, 0, now().minusHours(1), 0)).expect(200); // trái phép
        assertEquals("FRAUD", blacklistSource(cheat.id));
        SimCard replacement = new SimCard(newCardId());
        reissue(cheat, replacement).expect(409);
        get(ADMIN, "/api/cards/" + replacement.id).expect(404);
        delete(ADMIN, "/api/blacklist/" + cheat.id).expect(204);
        reissue(cheat, replacement).expect(200);

        SimCard lost = activeCard();
        act(lost.id, "report-lost").expect(200);
        reissue(lost, new SimCard(newCardId())).expect(200);
        assertEquals("REPLACED", blacklistSource(lost.id));
        SimCard revoked = activeCard();
        act(revoked.id, "revoke").expect(200);
        reissue(revoked, new SimCard(newCardId())).expect(409);
    }

    // ------------------------------------------------------------------ chuyển vé tháng

    private long passPrice(String type, Integer route, String category) {
        return get(KIOSK, "/api/passes/pricing?type=" + type + (route == null ? "" : "&routeId=" + route)
                + "&category=" + category).expect(200).num("price");
    }

    private SimCard cardWithPass(LocalDate expiry, LocalDateTime boughtAt) {
        long price = passPrice("SINGLE_ROUTE", FLAT_ROUTE, "NORMAL");
        SimCard c = activeCard();
        topUp(c, price, boughtAt.minusMinutes(1)).expect(200);
        signPass(KIOSK, c.id, PASS_SINGLE, FLAT_ROUTE, expiry, price, boughtAt, null).expect(200); // Q2
        JsonNode tx = postPass(KIOSK, c.next(BUY_PASS, price, FLAT_ROUTE, 0, boughtAt, PASS_SINGLE), "SINGLE_ROUTE",
                FLAT_ROUTE, expiry).expect(200).body();
        assertNull(anomaly(tx), tx.toString());
        assertEquals(expiry.toString(), card(c.id).path("passExpiry").asText());
        return c;
    }

    @Test
    void validPassIsHandedOverAndClaimedOnceByAnExactFreePurchase() {
        LocalDate expiry = today().plusDays(20);
        SimCard old = cardWithPass(expiry, now().minusDays(3));
        SimCard fresh = new SimCard(newCardId());
        JsonNode created = reissue(old, fresh).expect(200).body();
        JsonNode tp = created.path("transferPass");
        assertEquals("SINGLE_ROUTE", tp.path("passType").asText());
        assertEquals(FLAT_ROUTE, tp.path("passRoute").asInt());
        assertEquals(expiry.toString(), tp.path("passExpiry").asText());
        activate(fresh.id);
        assertEquals(tp, card(fresh.id).path("transferPass"), "kept on the new card until used");

        LocalDateTime t = now().minusMinutes(30);
        // sai tuyến, sai hạn, sai loại: Q2, bên phát hành từ chối ký; việc chuyển vé vẫn còn dùng được
        signPass(ADMIN, fresh.id, PASS_SINGLE, 32, expiry, 0, t, "TRANSFER").expect(409);
        signPass(ADMIN, fresh.id, PASS_SINGLE, FLAT_ROUTE, expiry.plusDays(10), 0, t.plusMinutes(1), "TRANSFER")
                .expect(409);
        signPass(ADMIN, fresh.id, PASS_INTERLINE, 0, expiry, 0, t.plusMinutes(1), "TRANSFER").expect(409);
        signPass(KIOSK, fresh.id, PASS_SINGLE, FLAT_ROUTE, expiry, 0, t.plusMinutes(2), "TRANSFER").expect(403);
        assertTrue(card(fresh.id).path("transferPass").isObject());

        SimCard fresh2 = fresh; // tiếp tục trên cùng chip với các bộ đếm kế tiếp
        signPass(ADMIN, fresh.id, PASS_SINGLE, FLAT_ROUTE, expiry, 0, t.plusMinutes(2), "TRANSFER").expect(200);
        JsonNode exact = postPass(KIOSK, fresh2.next(BUY_PASS, 0, FLAT_ROUTE, 0, t.plusMinutes(2), PASS_SINGLE),
                "SINGLE_ROUTE", FLAT_ROUTE, expiry).expect(200).body();
        assertNull(anomaly(exact), exact.toString());
        JsonNode j = card(fresh.id);
        assertTrue(j.path("transferPass").isNull(), j.toString());
        assertEquals("SINGLE_ROUTE", j.path("passType").asText());
        assertEquals(expiry.toString(), j.path("passExpiry").asText());

        signPass(ADMIN, fresh.id, PASS_SINGLE, FLAT_ROUTE, expiry, 0, t.plusMinutes(3), "TRANSFER").expect(409);
        JsonNode again = postPass(KIOSK, fresh2.next(BUY_PASS, 0, FLAT_ROUTE, 0, t.plusMinutes(3), PASS_SINGLE),
                "SINGLE_ROUTE", FLAT_ROUTE, expiry).expect(200).body();
        assertTrue(hasAnomaly(again, "UNAUTHORIZED_PASS"), "a free pass is claimed only once: " + again); // Q2
    }

    @Test
    void passExpiringTodayIsHandedOverButYesterdaysIsNot() {
        SimCard today = cardWithPass(today(), now().minusDays(2));
        JsonNode a = reissue(today, new SimCard(newCardId())).expect(200).body();
        assertEquals(today().toString(), a.path("transferPass").path("passExpiry").asText(), a.toString());

        SimCard yesterday = cardWithPass(today().minusDays(1), now().minusDays(3));
        JsonNode b = reissue(yesterday, new SimCard(newCardId())).expect(200).body();
        assertTrue(b.path("transferPass").isNull(), b.toString());
    }
}
