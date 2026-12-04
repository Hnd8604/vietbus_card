package com.buscard.backend.spec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * docs/API.md "Issuer" và UNAUTHORIZED_TOP_UP: mỗi TOP_UP đã ký để lại một phiếu (thẻ, số tiền, thời gian trong payload);
 * bản ghi TOP_UP phải khớp một phiếu chưa dùng của thẻ đó, nếu không sẽ bị gắn cờ và thẻ vào
 * danh sách đen với lý do FRAUD. Số tiền 1.000-5.000.000 (ngoài khoảng là 400), thẻ phải ACTIVE và không trong danh sách đen (409).
 */
class TopUpVoucherSpecTest extends SpecSupport {

    private void assertUnauthorized(SimCard c, JsonNode tx) {
        assertTrue(hasAnomaly(tx, "UNAUTHORIZED_TOP_UP"), tx.toString());
        assertEquals("FRAUD", blacklistSource(c.id));
    }

    private void assertAuthorized(SimCard c, JsonNode tx) {
        assertTrue(!hasAnomaly(tx, "UNAUTHORIZED_TOP_UP"), tx.toString());
        assertNull(blacklistEntry(c.id), "card must stay clean");
    }

    @Test
    void topUpNobodySignedIsUnauthorizedFraud() {
        SimCard c = activeCard();
        JsonNode tx = postRec(TERMINAL, c.next(TOP_UP, 200_000, 0, 0, now().minusMinutes(10), 0)).expect(200).body();
        assertUnauthorized(c, tx);
    }

    @Test
    void amountMustMatchTheVoucherExactly() {
        LocalDateTime t = now().minusMinutes(20);
        SimCard more = activeCard();
        signTopUp(KIOSK, more.id, 50_000, t).expect(200);
        assertUnauthorized(more, postRec(KIOSK, more.next(TOP_UP, 50_001, 0, 0, t, 0)).expect(200).body());
        SimCard less = activeCard();
        signTopUp(KIOSK, less.id, 50_000, t).expect(200);
        assertUnauthorized(less, postRec(KIOSK, less.next(TOP_UP, 49_999, 0, 0, t, 0)).expect(200).body());
    }

    @Test
    void payloadMinuteMustMatchExactly() {
        LocalDateTime t = now().minusMinutes(20);
        SimCard later = activeCard();
        signTopUp(KIOSK, later.id, 50_000, t).expect(200);
        assertUnauthorized(later, postRec(KIOSK, later.next(TOP_UP, 50_000, 0, 0, t.plusMinutes(1), 0)).expect(200).body());
        SimCard earlier = activeCard();
        signTopUp(KIOSK, earlier.id, 50_000, t).expect(200);
        assertUnauthorized(earlier,
                postRec(KIOSK, earlier.next(TOP_UP, 50_000, 0, 0, t.minusMinutes(1), 0)).expect(200).body());
        SimCard exact = activeCard();
        signTopUp(KIOSK, exact.id, 50_000, t).expect(200);
        assertAuthorized(exact, postRec(KIOSK, exact.next(TOP_UP, 50_000, 0, 0, t, 0)).expect(200).body());
    }

    @Test
    void aVoucherBelongsToOneCard() {
        LocalDateTime t = now().minusMinutes(20);
        SimCard owner = activeCard();
        SimCard thief = activeCard();
        signTopUp(KIOSK, owner.id, 80_000, t).expect(200);
        assertUnauthorized(thief, postRec(KIOSK, thief.next(TOP_UP, 80_000, 0, 0, t, 0)).expect(200).body());
        assertAuthorized(owner, postRec(KIOSK, owner.next(TOP_UP, 80_000, 0, 0, t, 0)).expect(200).body());
    }

    @Test
    void aVoucherIsUsedOnceButTwoVouchersAllowTwoTopUps() {
        LocalDateTime t = now().minusMinutes(30);
        SimCard c = activeCard();
        signTopUp(KIOSK, c.id, 20_000, t).expect(200);
        Rec first = c.next(TOP_UP, 20_000, 0, 0, t, 0);
        Rec second = c.next(TOP_UP, 20_000, 0, 0, t, 0);
        // bản bị phát lại đến trước: bản nào đến thứ hai là bản trái phép
        postRec(KIOSK, second).expect(200);
        JsonNode late = postRec(KIOSK, first).expect(200).body();
        assertUnauthorized(c, late);

        SimCard d = activeCard();
        signTopUp(KIOSK, d.id, 20_000, t).expect(200);
        signTopUp(KIOSK, d.id, 20_000, t).expect(200);
        assertAuthorized(d, postRec(KIOSK, d.next(TOP_UP, 20_000, 0, 0, t, 0)).expect(200).body());
        assertAuthorized(d, postRec(KIOSK, d.next(TOP_UP, 20_000, 0, 0, t, 0)).expect(200).body());
        assertEquals(40_000, card(d.id).path("balance").asLong());
    }

    @Test
    void concurrentRecordsCannotShareOneVoucher() throws Exception {
        for (int round = 0; round < 3; round++) {
            LocalDateTime t = now().minusMinutes(40);
            SimCard c = activeCard();
            signTopUp(KIOSK, c.id, 30_000, t).expect(200);
            List<Rec> recs = List.of(c.next(TOP_UP, 30_000, 0, 0, t, 0), c.next(TOP_UP, 30_000, 0, 0, t, 0),
                    c.next(TOP_UP, 30_000, 0, 0, t, 0));
            List<Res> results = concurrently(3, i -> () -> postRec(i == 0 ? KIOSK : TERMINAL, recs.get(i)));
            results.forEach(r -> r.expect(200));
            long unauthorized = txOf(c.id).stream().filter(x -> hasAnomaly(x, "UNAUTHORIZED_TOP_UP")).count();
            assertEquals(2, unauthorized, "exactly one record may use the voucher");
        }
    }

    @Test
    void amountLimitsAreInclusiveAndRefusalsLeaveNoVoucher() {
        SimCard c = activeCard();
        LocalDateTime t = now().minusMinutes(50);
        signTopUp(KIOSK, c.id, 999, t).expect(400);
        signTopUp(KIOSK, c.id, 0, t).expect(400);
        signTopUp(KIOSK, c.id, 5_000_001, t).expect(400);
        signTopUp(ADMIN, c.id, 5_000_001, t).expect(400);
        signTopUp(KIOSK, c.id, 1_000, t).expect(200);
        signTopUp(KIOSK, c.id, 5_000_000, t.plusMinutes(1)).expect(200);
        assertAuthorized(c, postRec(KIOSK, c.next(TOP_UP, 1_000, 0, 0, t, 0)).expect(200).body());
        assertAuthorized(c, postRec(KIOSK, c.next(TOP_UP, 5_000_000, 0, 0, t.plusMinutes(1), 0)).expect(200).body());
        assertUnauthorized(c, postRec(KIOSK, c.next(TOP_UP, 999, 0, 0, t, 0)).expect(200).body());
    }

    @Test
    void invalidPayloadTimeOrLengthIs400AndLeavesNoVoucher() {
        SimCard c = activeCard();
        LocalDateTime t = now().minusMinutes(50);
        byte[] month13 = topUpPayload(10_000, t);
        month13[6] = 13;
        byte[] day32 = topUpPayload(10_000, t);
        day32[7] = 32;
        byte[] hour25 = topUpPayload(10_000, t);
        hour25[8] = 25;
        byte[] noDate = topUpPayload(10_000, t);
        for (int i = 4; i < 10; i++) {
            noDate[i] = 0;
        }
        for (byte[] p : List.of(month13, day32, hour25, noDate, java.util.Arrays.copyOf(topUpPayload(10_000, t), 9),
                java.util.Arrays.copyOf(topUpPayload(10_000, t), 11), new byte[0])) {
            sign(KIOSK, c.id, INS_TOP_UP, p, null).expect(400);
        }
        sign(KIOSK, c.id, INS_TOP_UP, null, null).expect(400);
        assertUnauthorized(c, postRec(KIOSK, c.next(TOP_UP, 10_000, 0, 0, t, 0)).expect(200).body());
    }

    @Test
    void challengeMustBeSixteenBytes() {
        SimCard c = activeCard();
        sign(KIOSK, c.id, INS_TOP_UP, new byte[15], topUpPayload(10_000, now()), null).expect(400);
        sign(KIOSK, c.id, INS_TOP_UP, new byte[17], topUpPayload(10_000, now()), null).expect(400);
        Map<String, Object> m = new java.util.HashMap<>();
        m.put("cardId", c.id);
        m.put("ins", INS_TOP_UP);
        m.put("challengeBase64", "***");
        m.put("payloadBase64", b64(topUpPayload(10_000, now())));
        post(KIOSK, "/api/issuer/sign", m).expect(400);
        signTopUp(KIOSK, "NOSUCHCARD77", 10_000, now()).expect(404);
    }

    @Test
    void topUpIsRefusedForEveryCardThatIsNotActiveOrIsBlacklisted() {
        LocalDateTime t = now();
        SimCard notActivated = newCard("NORMAL");
        signTopUp(KIOSK, notActivated.id, 10_000, t).expect(409);

        SimCard adminLocked = activeCard();
        act(adminLocked.id, "lock").expect(200);
        signTopUp(KIOSK, adminLocked.id, 10_000, t).expect(409);

        SimCard pinLocked = activeCard();
        sync(KIOSK, pinLocked.id, "LOCKED", "PIN").expect(200);
        signTopUp(KIOSK, pinLocked.id, 10_000, t).expect(409);

        SimCard lost = activeCard();
        act(lost.id, "report-lost").expect(200);
        signTopUp(KIOSK, lost.id, 10_000, t).expect(409);

        SimCard banned = activeCard();
        post(ADMIN, "/api/blacklist", Map.of("cardId", banned.id, "reason", "thủ công")).expect(200);
        signTopUp(KIOSK, banned.id, 10_000, t).expect(409);
        signTopUp(ADMIN, banned.id, 10_000, t).expect(409);

        SimCard revoked = activeCard();
        act(revoked.id, "revoke").expect(200);
        signTopUp(KIOSK, revoked.id, 10_000, t).expect(409);

        SimCard expired = newCard("NORMAL", today().minusDays(1));
        activate(expired.id);
        assertEquals("EXPIRED", card(expired.id).path("status").asText());
        signTopUp(KIOSK, expired.id, 10_000, t).expect(409);
    }

    @Test
    void cardExpiringTodayStillTakesTopUpsUntilMidnight() {
        LocalDate day = today().plusDays(10);
        SimCard c = newCard("NORMAL", day);
        activate(c.id);
        travelTo(day.atTime(LocalTime.of(23, 59, 30)));
        assertEquals("ACTIVE", card(c.id).path("status").asText());
        signTopUp(KIOSK, c.id, 10_000, day.atTime(23, 59)).expect(200);
        travelTo(day.plusDays(1).atStartOfDay());
        assertEquals("EXPIRED", card(c.id).path("status").asText());
        signTopUp(KIOSK, c.id, 10_000, day.plusDays(1).atStartOfDay()).expect(409);
    }

    @Test
    void topUpTotalCountsOnlyAuthorizedMoney() {
        // một ngày không ai khác dùng, nên bản tổng hợp của ngày đó chỉ là của ta
        LocalDateTime t = LocalDateTime.of(2024, 2, 29, 10, 15);
        SimCard good = activeCard();
        signTopUp(KIOSK, good.id, 30_000, t).expect(200);
        postRec(KIOSK, good.next(TOP_UP, 30_000, 0, 0, t, 0)).expect(200);
        SimCard bad = activeCard();
        postRec(KIOSK, bad.next(TOP_UP, 70_000, 0, 0, t.plusMinutes(5), 0)).expect(200);
        JsonNode s = get(ADMIN, "/api/reports/summary?from=2024-02-29&to=2024-02-29").expect(200).body();
        assertEquals(30_000, s.path("topUpTotal").asLong(), s.toString());
        assertEquals(1, s.path("anomalies").asLong(), s.toString());
        assertEquals(0, s.path("fareRevenue").asLong(), "a top-up is not revenue");
    }
}
