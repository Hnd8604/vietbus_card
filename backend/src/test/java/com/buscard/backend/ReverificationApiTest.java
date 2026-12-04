package com.buscard.backend;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.buscard.common.CardConstants;
import com.buscard.common.CardConstants.Category;
import com.buscard.common.CardConstants.TxType;
import com.fasterxml.jackson.databind.JsonNode;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpMethod;
import org.springframework.jdbc.core.JdbcTemplate;

/** Tái hiện các phát hiện của vòng kiểm định lại (Q4), mỗi test viết trước khi sửa. */
class ReverificationApiTest extends ApiTestSupport {

    private static final int PASS = CardConstants.FLAG_PASS_USED;

    @Autowired
    private JdbcTemplate jdbc;

    private JsonNode txAt(Card c, long counter) throws Exception {
        for (JsonNode t : get(ADMIN, "/api/transactions/card/" + c.id()).expect(200).body()) {
            if (t.path("txCounter").asLong() == counter) {
                return t;
            }
        }
        throw new AssertionError("no tx " + counter);
    }

    private String anomaly(Card c, long counter) throws Exception {
        JsonNode a = txAt(c, counter).path("anomaly");
        return a.isNull() ? null : a.asText();
    }

    private String banSource(Card c) throws Exception {
        JsonNode e = blacklistEntry(c.id());
        return e == null ? null : e.path("source").asText();
    }

    private static boolean has(String anomaly, String code) {
        return anomaly != null && java.util.List.of(anomaly.split(",")).contains(code);
    }

    // ------------------------------------------------------------------ N1

    /**
     * N1: chủ thẻ bỏ một bản ghi khỏi máy đọc của chính mình; từ đó mọi lần quẹt xuống tự tạo
     * tính 0 đồng vẫn phải được xét.
     */
    @Test
    void discardedRecordDoesNotSwitchOffFareChecks() throws Exception {
        Card c = activeCard();
        topUp(c, 1, 100_000, 100_000).expect(200);                                        // #1
        LocalDateTime t = RECENT.plusMinutes(1);
        tx(c, 2, TxType.TAP_IN, 0, 100_000, 86, 8601, t, 0).expect(200);                  // #2 quẹt lên trực tuyến
        // #3 máy đọc riêng: tapOut(86, trạm cuối, now, 0), không bao giờ gửi lên
        tx(c, 4, TxType.TAP_IN, 0, 100_000, 1, 101, t.plusMinutes(2), 0).expect(200);     // #4 máy đọc riêng, FLAT, 0
        long counter = 5;
        for (int i = 0; i < 3; i++) {
            tx(c, counter, TxType.TAP_IN, 0, 100_000, 86, 8601, t.plusMinutes(3 + 2L * i), 0).expect(200);
            tx(c, counter + 1, TxType.TAP_OUT, 0, 100_000, 86, 8607, t.plusMinutes(4 + 2L * i), 0).expect(200);
            counter += 2;
        }
        assertTrue(has(anomaly(c, 4), "FARE_MISMATCH"), "#4 " + anomaly(c, 4));
        for (long n : new long[] {6, 8, 10}) {
            assertTrue(has(anomaly(c, n), "FARE_MISMATCH"), "#" + n + " " + anomaly(c, n));
        }
        assertEquals("FRAUD", banSource(c));
    }

    @Test
    void tapOutWhoseTapInIsMissingIsJudgedByTheCheapestPossibleBoarding() throws Exception {
        Card c = activeCard();
        topUp(c, 1, 100_000, 100_000).expect(200);
        // #2 (lần quẹt lên) không bao giờ đến; 5.000 là giá cho 0 trạm, mức thấp nhất mọi lần lên xe có thể tốn
        assertEquals("COUNTER_GAP", tx(c, 3, TxType.TAP_OUT, 5_000, 95_000, 86, 8604, RECENT, 0).expect(200)
                .text("anomaly"));
        assertNull(blacklistEntry(c.id()));
        Card d = activeCard();
        topUp(d, 1, 100_000, 100_000).expect(200);
        assertTrue(has(tx(d, 3, TxType.TAP_OUT, 4_000, 96_000, 86, 8604, RECENT, 0).expect(200).text("anomaly"),
                "FARE_MISMATCH"));
        assertEquals("FRAUD", banSource(d));
    }

    @Test
    void penaltyWhoseForgottenTripIsMissingIsJudgedByTheSmallestPenalty() throws Exception {
        Card c = activeCard();
        topUp(c, 1, 100_000, 100_000).expect(200);
        // #2 lần quẹt lên của chuyến quên quẹt còn thiếu: tuyến 86 là tuyến theo chặng duy nhất (phạt 20.000)
        assertEquals("COUNTER_GAP", tx(c, 3, TxType.TAP_IN, 27_000, 73_000, 1, 101, RECENT, CardConstants.FLAG_PENALTY)
                .expect(200).text("anomaly"));
        Card d = activeCard();
        topUp(d, 1, 100_000, 100_000).expect(200);
        assertTrue(has(tx(d, 3, TxType.TAP_IN, 7_000, 93_000, 1, 101, RECENT, CardConstants.FLAG_PENALTY)
                .expect(200).text("anomaly"), "FARE_MISMATCH"));
        assertEquals("FRAUD", banSource(d));
    }

    @Test
    void passRideBehindAGapIsJudgedBySignedPassVouchers() throws Exception {
        Card c = activeCard();
        topUp(c, 1, 500_000, 500_000).expect(200);
        signPass(KIOSK, c, 1, 1, PASS_TIME.toLocalDate().plusDays(30), 140_000, PASS_TIME, null).expect(200);
        // #2, lần mua, bị giữ lại; chuyến đi phía sau được bao phủ bởi thứ bên phát hành đã ký
        assertEquals("COUNTER_GAP", tx(c, 3, TxType.TAP_IN, 0, 360_000, 1, 101, PASS_TIME.plusMinutes(1), PASS)
                .expect(200).text("anomaly"));
        Card d = activeCard();
        topUp(d, 1, 500_000, 500_000).expect(200);
        assertTrue(has(tx(d, 3, TxType.TAP_IN, 0, 500_000, 1, 101, PASS_TIME.plusMinutes(1), PASS).expect(200)
                .text("anomaly"), "PASS_NOT_FOUND"));
        assertEquals("FRAUD", banSource(d));
    }

    @Test
    void gapUnfilledForThreeDaysIsReportedAsStaleButNotBanned() throws Exception {
        Card c = activeCard();
        topUp(c, 1, 100_000, 100_000).expect(200);
        tx(c, 3, TxType.TAP_IN, 7_000, 86_000, 1, 101, RECENT, 0).expect(200);
        tx(c, 4, TxType.TAP_IN, 7_000, 79_000, 1, 101, RECENT.plusMinutes(1), 0).expect(200);
        assertEquals("COUNTER_GAP", anomaly(c, 3));
        jdbc.update("update transactions set recorded_at = ? where card_id = ? and tx_counter = 3",
                Timestamp.from(Instant.now().minus(71, ChronoUnit.HOURS)), c.id());
        tx(c, 5, TxType.TAP_IN, 7_000, 72_000, 1, 101, RECENT.plusMinutes(2), 0).expect(200);
        assertEquals("COUNTER_GAP", anomaly(c, 3), "not stale before 72 hours");

        jdbc.update("update transactions set recorded_at = ? where card_id = ? and tx_counter = 3",
                Timestamp.from(Instant.now().minus(73, ChronoUnit.HOURS)), c.id());
        tx(c, 6, TxType.TAP_IN, 7_000, 65_000, 1, 101, RECENT.plusMinutes(3), 0).expect(200);
        assertEquals("COUNTER_GAP,COUNTER_GAP_STALE", anomaly(c, 3));
        assertNotNull(audit("COUNTER_GAP_STALE", c.id()));
        assertNull(blacklistEntry(c.id()));
        // cuối cùng đã lấp đủ: cả hai cờ đều mất
        tx(c, 2, TxType.TAP_IN, 7_000, 93_000, 1, 101, RECENT.minusMinutes(1), 0).expect(200);
        assertNull(anomaly(c, 3));
    }

    // ------------------------------------------------------------------ N2 / L2

    /** N2: được nâng đối tượng, rồi một lần quẹt hợp lệ trong cùng phút. */
    @Test
    void tapInTheMinuteOfAnUpgradeIsNotFraud() throws Exception {
        Card c = activeCard(Category.NORMAL);
        topUp(c, 1, 100_000, 100_000).expect(200);
        put(ADMIN, "/api/passengers/" + c.passengerId(), passengerBody("Nguyễn Văn A", Category.STUDENT)).expect(200);
        LocalDateTime sameMinute = LocalDateTime.now().truncatedTo(ChronoUnit.MINUTES);
        assertNull(tx(c, 2, TxType.TAP_IN, 3_500, 96_500, 1, 101, sameMinute, 0).expect(200).text("anomaly"));
        // máy có đồng hồ chậm ba phút
        assertNull(tx(c, 3, TxType.TAP_IN, 3_500, 93_000, 1, 101, sameMinute.minusMinutes(3), 0).expect(200)
                .text("anomaly"));
        assertNull(blacklistEntry(c.id()));
    }

    /** L2: lần trừ tiền trực tuyến đúng trong phút hạ đối tượng. */
    @Test
    void correctChargeInTheMinuteOfADowngradeIsNotFlagged() throws Exception {
        Card c = activeCard(Category.STUDENT);
        topUp(c, 1, 100_000, 100_000).expect(200);
        put(ADMIN, "/api/passengers/" + c.passengerId(), passengerBody("Nguyễn Văn A", Category.NORMAL)).expect(200);
        LocalDateTime sameMinute = LocalDateTime.now().truncatedTo(ChronoUnit.MINUTES);
        assertNull(tx(c, 2, TxType.TAP_IN, 7_000, 93_000, 1, 101, sameMinute, 0).expect(200).text("anomaly"));
    }

    /** Dời một mục lịch sử đối tượng về quá khứ (thẻ mới được phát hành vài giây trước). */
    private void backdate(Card c, String category, ChronoUnit unit, long amount) {
        jdbc.update("update card_category_history set since = ? where card_id = ? and category = ?",
                Timestamp.from(Instant.now().minus(amount, unit)), c.id(), category);
    }

    @Test
    void categoryWindowsAreTenMinutesForMismatchAndThirtyDaysToADayAfterForFraud() throws Exception {
        // hạ đối tượng 20 phút trước (lịch sử được dời lùi): giá học sinh lúc này nằm ngoài ±10 phút
        Card c = activeCard(Category.STUDENT);
        topUp(c, 1, 100_000, 100_000).expect(200);
        put(ADMIN, "/api/passengers/" + c.passengerId(), passengerBody("Nguyễn Văn A", Category.NORMAL)).expect(200);
        backdate(c, "STUDENT", ChronoUnit.DAYS, 1);
        backdate(c, "NORMAL", ChronoUnit.MINUTES, 20);
        LocalDateTime now = LocalDateTime.now().truncatedTo(ChronoUnit.MINUTES);
        assertEquals("FARE_MISMATCH", tx(c, 2, TxType.TAP_IN, 3_500, 96_500, 1, 101, now, 0).expect(200)
                .text("anomaly"));
        assertNull(blacklistEntry(c.id()), "a student within the last 30 days");
        // 8 phút sau khi hạ đối tượng giá học sinh vẫn khớp
        Card near = activeCard(Category.STUDENT);
        topUp(near, 1, 100_000, 100_000).expect(200);
        put(ADMIN, "/api/passengers/" + near.passengerId(), passengerBody("Nguyễn Văn A", Category.NORMAL))
                .expect(200);
        backdate(near, "STUDENT", ChronoUnit.DAYS, 1);
        backdate(near, "NORMAL", ChronoUnit.MINUTES, 8);
        assertNull(tx(near, 2, TxType.TAP_IN, 3_500, 96_500, 1, 101, now, 0).expect(200).text("anomaly"));

        // giá học sinh 20 phút trước khi nâng đối tượng: ngoài ±10 phút nhưng trong 24 giờ, nên không gian lận
        Card d = activeCard(Category.NORMAL);
        topUp(d, 1, 100_000, 100_000).expect(200);
        put(ADMIN, "/api/passengers/" + d.passengerId(), passengerBody("Nguyễn Văn A", Category.STUDENT)).expect(200);
        assertEquals("FARE_MISMATCH", tx(d, 2, TxType.TAP_IN, 3_500, 96_500, 1, 101, now.minusMinutes(20), 0)
                .expect(200).text("anomaly"));
        assertNull(blacklistEntry(d.id()));
        // nhưng không gì bào chữa được việc trả thấp hơn giá rẻ nhất của mọi đối tượng thẻ từng có
        assertEquals("FARE_MISMATCH", tx(d, 3, TxType.TAP_IN, 1_000, 95_500, 1, 101, now, 0).expect(200)
                .text("anomaly"));
        assertEquals("FRAUD", banSource(d));
    }

    // ------------------------------------------------------------------ N3

    /** N3: máy bán vé ký lần mua ghi ngày một năm sau. */
    @Test
    void issuerRefusesPayloadsDatedAheadOfTheServer() throws Exception {
        Card c = activeCard();
        topUp(c, 1, 500_000, 500_000).expect(200);
        LocalDateTime ahead = LocalDateTime.now().plusYears(1);
        signPass(KIOSK, c, 1, 1, ahead.toLocalDate().plusDays(30), 140_000, ahead, null).expect(409);
        sign(KIOSK, c.id(), CardConstants.INS_TOP_UP, topUpPayload(10_000, ahead), null).expect(409);
        LocalDateTime sixMinutes = LocalDateTime.now().plusMinutes(6).truncatedTo(ChronoUnit.MINUTES).plusMinutes(1);
        sign(KIOSK, c.id(), CardConstants.INS_TOP_UP, topUpPayload(10_000, sixMinutes), null).expect(409);
        LocalDateTime soon = LocalDateTime.now().plusMinutes(3);
        sign(KIOSK, c.id(), CardConstants.INS_TOP_UP, topUpPayload(10_000, soon), null).expect(200);
        signPass(KIOSK, c, 1, 1, soon.toLocalDate().plusDays(30), 140_000, soon, null).expect(200);
    }

    @Test
    void passDoesNotCoverRidesBeforeItsPurchaseDate() throws Exception {
        Card c = activeCard();
        LocalDateTime bought = LocalDate.now().minusDays(2).atTime(10, 0);
        // Q7: bản ghi đầu tiên của thẻ ghi ngày trước các chuyến đi, không phải sau (nếu sau sẽ là TIME_REGRESSION)
        authorizeTopUp(c, 500_000, bought.minusDays(2));
        tx(c, 1, TxType.TOP_UP, 500_000, 500_000, 0, 0, bought.minusDays(2), 0).expect(200);
        signPass(KIOSK, c, 1, 1, bought.toLocalDate().plusDays(30), 140_000, bought, null).expect(200);
        tx(c, 2, TxType.BUY_PASS, 140_000, 360_000, 1, 0, bought, 1).expect(200);
        assertNull(tx(c, 3, TxType.TAP_IN, 0, 360_000, 1, 101, bought.plusHours(1), PASS).expect(200).text("anomaly"));
        assertTrue(has(tx(c, 4, TxType.TAP_IN, 0, 360_000, 1, 101, bought.minusDays(1), PASS).expect(200)
                .text("anomaly"), "PASS_NOT_FOUND"));
    }

    // ------------------------------------------------------------------ L3

    /** L3: phiên chủ thẻ chỉ dùng được với phiên đăng nhập đã mở nó. */
    @Test
    void holderSessionIsBoundToTheLoginThatOpenedIt() throws Exception {
        Card c = activeCard();
        asHolderOf(c, 0);
        get(KIOSK, "/api/passengers/" + c.passengerId()).expect(200);
        String otherLogin = login("kiosk", "kiosk123").expect(200).text("token");
        callWithToken(otherLogin, HttpMethod.GET, "/api/passengers/" + c.passengerId(), null).expect(403);
        assertTrue(callWithToken(otherLogin, HttpMethod.GET, "/api/cards/" + c.id(), null).expect(200)
                .at("passengerName").isNull());
        get(KIOSK, "/api/passengers/" + c.passengerId()).expect(200);
    }

    // ------------------------------------------------------------------ doanh thu

    @Test
    void unauthorizedPassIsNotRevenue() throws Exception {
        Card c = activeCard();
        LocalDateTime day = LocalDateTime.of(2025, 9, 3, 10, 0);
        authorizeTopUp(c, 500_000, day);
        tx(c, 1, TxType.TOP_UP, 500_000, 500_000, 0, 0, day, 0).expect(200);
        assertEquals("UNAUTHORIZED_PASS", tx(c, 2, TxType.BUY_PASS, 140_000, 360_000, 1, 0, day.plusMinutes(1), 1)
                .expect(200).text("anomaly"));
        Reply s = get(ADMIN, "/api/reports/summary?from=2025-09-03&to=2025-09-03").expect(200);
        assertEquals(0, s.num("passRevenue"));
        for (JsonNode row : get(ADMIN, "/api/reports/revenue?from=2025-09-03&to=2025-09-03").expect(200).body()) {
            assertEquals(0, row.path("passRevenue").asLong(), row.toString());
        }
    }
}
