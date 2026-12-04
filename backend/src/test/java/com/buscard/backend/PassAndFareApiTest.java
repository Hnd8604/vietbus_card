package com.buscard.backend;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.buscard.common.CardConstants;
import com.buscard.common.CardConstants.Category;
import com.buscard.common.CardConstants.TxType;
import com.fasterxml.jackson.databind.JsonNode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

/** Mua vé tháng có chữ ký bên phát hành, đối soát giá vé và thay đổi đối tượng. */
class PassAndFareApiTest extends ApiTestSupport {

    private static final int SINGLE = 1;
    private static final int INTERLINE = 2;
    private static final int PASS = CardConstants.FLAG_PASS_USED;
    private static final int PENALTY = CardConstants.FLAG_PENALTY;
    private static final LocalDate DAY = PASS_TIME.toLocalDate();

    private String anomaly(Card c, long counter) throws Exception {
        for (JsonNode t : get(ADMIN, "/api/transactions/card/" + c.id()).expect(200).body()) {
            if (t.path("txCounter").asLong() == counter) {
                return t.path("anomaly").isNull() ? null : t.path("anomaly").asText();
            }
        }
        throw new AssertionError("no tx " + counter);
    }

    private String banSource(Card c) throws Exception {
        JsonNode e = blacklistEntry(c.id());
        return e == null ? null : e.path("source").asText();
    }

    @Autowired
    private JdbcTemplate jdbc;

    /** Dời một mục lịch sử đối tượng về quá khứ (thẻ mới được phát hành vài giây trước). */
    private void backdate(Card c, String category, ChronoUnit unit, long amount) {
        jdbc.update("update card_category_history set since = ? where card_id = ? and category = ?",
                java.sql.Timestamp.from(java.time.Instant.now().minus(amount, unit)), c.id(), category);
    }

    private Card funded(Category category, long amount) throws Exception {
        Card c = activeCard(category);
        topUp(c, 1, amount, amount).expect(200);
        return c;
    }

    // ------------------------------------------------------------------ ký vé tháng

    @Test
    void issuerSignsOnlyTheBackendPriceAndAtMostThirtyDays() throws Exception {
        Card c = funded(Category.STUDENT, 500_000);
        long price = 70_000; // tuyến 1, học sinh
        signPass(KIOSK, c, SINGLE, 1, DAY.plusDays(30), price, PASS_TIME, null).expect(200);
        signPass(KIOSK, c, SINGLE, 1, DAY.plusDays(10), price, PASS_TIME, null).expect(200);
        signPass(KIOSK, c, SINGLE, 1, DAY.plusDays(30), price - 1, PASS_TIME, null).expect(409);
        signPass(KIOSK, c, SINGLE, 1, DAY.plusDays(30), 140_000, PASS_TIME, null).expect(409); // giá NORMAL
        signPass(KIOSK, c, SINGLE, 1, DAY.plusDays(31), price, PASS_TIME, null).expect(409);
        signPass(KIOSK, c, SINGLE, 1, DAY, price, PASS_TIME, null).expect(409);
        signPass(KIOSK, c, INTERLINE, 0, DAY.plusDays(30), 140_000, PASS_TIME, null).expect(200);
        signPass(KIOSK, c, INTERLINE, 1, DAY.plusDays(30), 140_000, PASS_TIME, null).expect(400);
        signPass(KIOSK, c, 3, 1, DAY.plusDays(30), price, PASS_TIME, null).expect(400);
        signPass(KIOSK, c, SINGLE, 64_999, DAY.plusDays(30), price, PASS_TIME, null).expect(404);
        sign(KIOSK, c.id(), CardConstants.INS_BUY_PASS, new byte[] {1, 0, 1}, null).expect(400);
        signPass(TERMINAL, c, SINGLE, 1, DAY.plusDays(30), price, PASS_TIME, null).expect(403);
        signPass(KIOSK, c, SINGLE, 1, DAY.plusDays(30), 0, PASS_TIME, "TRANSFER").expect(403);
        signPass(ADMIN, c, SINGLE, 1, DAY.plusDays(30), price, PASS_TIME, null).expect(200);

        Card fresh = activeCard();
        action(fresh.id(), "lock").expect(200);
        signPass(KIOSK, fresh, SINGLE, 1, DAY.plusDays(30), 140_000, PASS_TIME, null).expect(409);
        Card inactive = newCard(Category.NORMAL);
        signPass(KIOSK, inactive, SINGLE, 1, DAY.plusDays(30), 140_000, PASS_TIME, null).expect(409);
        JsonNode logged = audit("ISSUER_SIGN", c.id());
        assertTrue(logged.path("detail").asText().contains("BUY_PASS"), logged.toString());
    }

    @Test
    void renewalBuildsOnTheReconciledPassOnly() throws Exception {
        Card c = funded(Category.NORMAL, 1_000_000);
        LocalDate first = DAY.plusDays(30);
        buyPass(c, 2, SINGLE, 1, 140_000, 860_000, first).expect(200);
        // gia hạn cùng vé tháng: tối đa 30 ngày sau hạn hiện tại
        signPass(KIOSK, c, SINGLE, 1, first.plusDays(31), 140_000, PASS_TIME, null).expect(409);
        assertNull(buyPass(c, 3, SINGLE, 1, 140_000, 720_000, first.plusDays(30)).expect(200).text("anomaly"));
        assertEquals(first.plusDays(30).toString(), card(c.id()).text("passExpiry"));
        // loại khác bắt đầu tính từ ngày mua
        signPass(KIOSK, c, INTERLINE, 0, first.plusDays(60), 280_000, PASS_TIME, null).expect(409);
        signPass(KIOSK, c, SINGLE, 32, first.plusDays(30), 160_000, PASS_TIME, null).expect(409);
        assertNull(buyPass(c, 4, INTERLINE, 0, 280_000, 440_000, DAY.plusDays(30)).expect(200).text("anomaly"));
        assertEquals("INTERLINE", card(c.id()).text("passType"));
    }

    @Test
    void signedExpiryWinsOverWhatTheTerminalClaims() throws Exception {
        Card c = funded(Category.NORMAL, 500_000);
        signPass(KIOSK, c, SINGLE, 1, DAY.plusDays(30), 140_000, PASS_TIME, null).expect(200);
        assertNull(postPass(c, 2, SINGLE, 1, 140_000, 360_000, DAY.plusYears(5)).expect(200).text("anomaly"));
        assertEquals(DAY.plusDays(30).toString(), card(c.id()).text("passExpiry"));
    }

    @Test
    void purchaseNobodySignedIsUnauthorizedBlacklistedAndNotRecognised() throws Exception {
        Card c = funded(Category.NORMAL, 500_000);
        Reply r = postPass(c, 2, SINGLE, 1, 140_000, 360_000, DAY.plusDays(30)).expect(200);
        assertEquals("UNAUTHORIZED_PASS", r.text("anomaly"));
        assertEquals("NONE", card(c.id()).text("passType"));
        assertEquals("FRAUD", banSource(c));
        assertNotNull(audit("FRAUD_DETECTED", c.id()));
        assertEquals(360_000, card(c.id()).num("balance"), "the chip balance is what the chip says");

        // một phiếu, một lần mua; và phiếu phải khớp giá, phút, loại và tuyến
        Card d = funded(Category.NORMAL, 500_000);
        signPass(KIOSK, d, SINGLE, 1, DAY.plusDays(30), 140_000, PASS_TIME, null).expect(200);
        assertNull(postPass(d, 2, SINGLE, 1, 140_000, 360_000, DAY.plusDays(30)).expect(200).text("anomaly"));
        assertEquals("UNAUTHORIZED_PASS", postPass(d, 3, SINGLE, 1, 140_000, 220_000, DAY.plusDays(30))
                .expect(200).text("anomaly"));
        assertEquals(DAY.plusDays(30).toString(), card(d.id()).text("passExpiry"));
        for (int[] wrong : new int[][] {{INTERLINE, 0, 140_000}, {SINGLE, 32, 140_000}, {SINGLE, 1, 139_000}}) {
            Card e = funded(Category.NORMAL, 500_000);
            signPass(KIOSK, e, SINGLE, 1, DAY.plusDays(30), 140_000, PASS_TIME, null).expect(200);
            assertTrue(postPass(e, 2, wrong[0], wrong[1], wrong[2], 500_000 - wrong[2], DAY.plusDays(30))
                    .expect(200).text("anomaly").contains("UNAUTHORIZED_PASS"));
        }
        // gửi lại bản ghi đã được chấp nhận không phải lần mua thứ hai
        assertNull(postPass(d, 2, SINGLE, 1, 140_000, 360_000, DAY.plusDays(30)).expect(200).text("anomaly"));
    }

    @Test
    void handedOverPassIsSignedForAdminsOnlyAndClaimedOnce() throws Exception {
        Card old = funded(Category.NORMAL, 500_000);
        LocalDate expiry = DAY.plusDays(30);
        buyPass(old, 2, SINGLE, 1, 140_000, 360_000, expiry).expect(200);
        Card fresh = new Card(newCardId(), com.buscard.common.RsaKeys.generate1024(), old.passengerId());
        post(ADMIN, "/api/cards/" + old.id() + "/reissue", Map.of("newCardId", fresh.id(), "publicKeyBase64",
                fresh.publicKey(), "cardExpiry", EXPIRY.toString(), "reason", "hỏng")).expect(200);
        activate(fresh.id());
        signPass(KIOSK, fresh, SINGLE, 1, expiry, 0, PASS_TIME, "TRANSFER").expect(403);
        signPass(ADMIN, fresh, SINGLE, 1, expiry.plusDays(1), 0, PASS_TIME, "TRANSFER").expect(409);
        signPass(ADMIN, fresh, SINGLE, 32, expiry, 0, PASS_TIME, "TRANSFER").expect(409);
        signPass(ADMIN, fresh, SINGLE, 1, expiry, 1_000, PASS_TIME, "TRANSFER").expect(409);
        signPass(ADMIN, fresh, SINGLE, 1, expiry, 0, PASS_TIME, null).expect(409); // miễn phí, nhưng không phải khoản chuyển

        signPass(ADMIN, fresh, SINGLE, 1, expiry, 0, PASS_TIME, "TRANSFER").expect(200);
        assertNull(postPass(fresh, 1, SINGLE, 1, 0, 0, expiry).expect(200).text("anomaly"));
        Reply c = card(fresh.id());
        assertTrue(c.at("transferPass").isNull());
        assertEquals(expiry.toString(), c.text("passExpiry"));
        signPass(ADMIN, fresh, SINGLE, 1, expiry, 0, PASS_TIME, "TRANSFER").expect(409);
    }

    // ------------------------------------------------------------------ giá vé

    @Test
    void ridesChargedTheBackendFareRaiseNoFlag() throws Exception {
        Card c = funded(Category.STUDENT, 100_000);
        LocalDateTime t = RECENT;
        assertNull(tx(c, 2, TxType.TAP_IN, 3_500, 96_500, 1, 101, t, 0).expect(200).text("anomaly"));
        assertNull(tx(c, 3, TxType.TAP_IN, 0, 96_500, 86, 8601, t.plusMinutes(1), 0).expect(200).text("anomaly"));
        assertNull(tx(c, 4, TxType.TAP_OUT, 5_000, 91_500, 86, 8603, t.plusMinutes(2), 0).expect(200).text("anomaly"));
        assertNull(tx(c, 5, TxType.TAP_IN, 0, 91_500, 86, 8601, t.plusMinutes(3), 0).expect(200).text("anomaly"));
        // quên quẹt xuống: tiền phạt học sinh của tuyến 86 (10.000) cộng giá học sinh của tuyến 1
        assertNull(tx(c, 6, TxType.TAP_IN, 13_500, 78_000, 1, 101, t.plusMinutes(4), PENALTY).expect(200)
                .text("anomaly"));
        assertNull(blacklistEntry(c.id()));
    }

    @Test
    void underchargedRideIsFraudAndOverchargedRideIsOnlyFlagged() throws Exception {
        Card over = funded(Category.NORMAL, 100_000);
        assertEquals("FARE_MISMATCH", tx(over, 2, TxType.TAP_IN, 8_000, 92_000, 1, 101, RECENT, 0).expect(200)
                .text("anomaly"));
        assertNull(blacklistEntry(over.id()));

        Card under = funded(Category.NORMAL, 100_000);
        assertEquals("FARE_MISMATCH", tx(under, 2, TxType.TAP_IN, 3_500, 96_500, 1, 101, RECENT, 0).expect(200)
                .text("anomaly"));
        assertEquals("FRAUD", banSource(under));

        Card shortRide = funded(Category.NORMAL, 100_000);
        tx(shortRide, 2, TxType.TAP_IN, 0, 100_000, 86, 8601, RECENT, 0).expect(200);
        // 8601 -> 8605 là 4 trạm: 5.000 + 4 x 2.500 = 15.000
        assertEquals("FARE_MISMATCH", tx(shortRide, 3, TxType.TAP_OUT, 10_000, 90_000, 86, 8605, RECENT, 0)
                .expect(200).text("anomaly"));
        assertEquals("FRAUD", banSource(shortRide));

        Card noPenalty = funded(Category.NORMAL, 100_000);
        tx(noPenalty, 2, TxType.TAP_IN, 0, 100_000, 86, 8601, RECENT, 0).expect(200);
        assertEquals("FARE_MISMATCH", tx(noPenalty, 3, TxType.TAP_IN, 7_000, 93_000, 1, 101, RECENT, PENALTY)
                .expect(200).text("anomaly"));
        assertEquals("FRAUD", banSource(noPenalty));
    }

    @Test
    void fareIsJudgedAtOnceWithTheCheapestPossibleBoarding() throws Exception {
        Card c = funded(Category.NORMAL, 100_000);
        // Q4: bộ đếm 3 là lần quẹt xuống mà lần quẹt lên (bộ đếm 2) còn thiếu; nó được xét ngay, giả định
        // trạm lên rẻ nhất (5.000), nên 1.000 đã là trả thiếu
        assertEquals("COUNTER_GAP,FARE_MISMATCH", tx(c, 3, TxType.TAP_OUT, 1_000, 99_000, 86, 8605, RECENT, 0)
                .expect(200).text("anomaly"));
        assertEquals("FRAUD", banSource(c));
        assertEquals("BLACKLISTED_CARD", tx(c, 2, TxType.TAP_IN, 0, 100_000, 86, 8601, RECENT, 0).expect(200)
                .text("anomaly"));
        assertEquals("FARE_MISMATCH", anomaly(c, 3));
        assertEquals("FRAUD", banSource(c));
    }

    @Test
    void passRideNeedsAReconciledPassForThatRouteAndDay() throws Exception {
        Card none = funded(Category.NORMAL, 100_000);
        assertEquals("PASS_NOT_FOUND", tx(none, 2, TxType.TAP_IN, 0, 100_000, 1, 101, RECENT, PASS).expect(200)
                .text("anomaly"));
        assertEquals("FRAUD", banSource(none));

        Card holder = funded(Category.NORMAL, 500_000);
        LocalDateTime t = PASS_TIME.plusMinutes(1);
        buyPass(holder, 2, SINGLE, 1, 140_000, 360_000, DAY.plusDays(30)).expect(200);
        assertNull(tx(holder, 3, TxType.TAP_IN, 0, 360_000, 1, 101, t, PASS).expect(200).text("anomaly"));
        assertEquals("PASS_NOT_FOUND", tx(holder, 4, TxType.TAP_IN, 0, 360_000, 32, 3201, t, PASS).expect(200)
                .text("anomaly"));
        assertEquals("FRAUD", banSource(holder));

        Card expired = funded(Category.NORMAL, 500_000);
        buyPass(expired, 2, SINGLE, 1, 140_000, 360_000, DAY.plusDays(1)).expect(200);
        assertTrue(tx(expired, 3, TxType.TAP_IN, 0, 360_000, 1, 101, t.plusDays(2), PASS).expect(200)
                .text("anomaly").contains("PASS_NOT_FOUND"));

        // vé tháng mua sau chuyến đi, gửi lên trước, không bao phủ chuyến đó
        Card late = funded(Category.NORMAL, 500_000);
        signPass(KIOSK, late, INTERLINE, 0, DAY.plusDays(30), 280_000, PASS_TIME, null).expect(200);
        postPass(late, 3, INTERLINE, 0, 280_000, 220_000, DAY.plusDays(30)).expect(200);
        tx(late, 2, TxType.TAP_IN, 0, 500_000, 1, 101, PASS_TIME.minusMinutes(5), PASS).expect(200);
        assertEquals("PASS_NOT_FOUND", anomaly(late, 2));
    }

    @Test
    void interlinePassCoversDistanceTripsJudgedByTheBoardingDay() throws Exception {
        Card c = activeCard(Category.NORMAL);
        LocalDate last = LocalDate.now().minusDays(2);
        LocalDateTime bought = last.minusDays(3).atTime(10, 0);
        // Q7: bản ghi đầu tiên của thẻ ghi ngày trước các chuyến đi, không phải sau (nếu sau sẽ là TIME_REGRESSION)
        authorizeTopUp(c, 500_000, bought.minusHours(1));
        tx(c, 1, TxType.TOP_UP, 500_000, 500_000, 0, 0, bought.minusHours(1), 0).expect(200);
        signPass(KIOSK, c, INTERLINE, 0, last, 280_000, bought, null).expect(200);
        tx(c, 2, TxType.BUY_PASS, 280_000, 220_000, 0, 0, bought, INTERLINE).expect(200);
        LocalDateTime board = last.atTime(23, 50);
        assertNull(tx(c, 3, TxType.TAP_IN, 0, 220_000, 86, 8601, board, PASS).expect(200).text("anomaly"));
        // vé tháng đã hết hạn khi quẹt xuống, nhưng chuyến bắt đầu khi vé còn hạn
        assertNull(tx(c, 4, TxType.TAP_OUT, 0, 220_000, 86, 8607, board.plusMinutes(20), PASS).expect(200)
                .text("anomaly"));
        assertNull(blacklistEntry(c.id()));
    }

    // ------------------------------------------------------------------ thay đổi đối tượng

    @Test
    void passengerCategoryFollowsOntoCardsUntilTheChipIsUpdated() throws Exception {
        Card c = activeCard(Category.STUDENT);
        Card spare = activeCard(Category.STUDENT);
        // một thẻ thứ hai của cùng hành khách, và một thẻ đã thu hồi không được thay đổi
        Card second = new Card(newCardId(), com.buscard.common.RsaKeys.generate1024(), c.passengerId());
        post(ADMIN, "/api/cards", cardBody(second.id(), second.publicKey(), Category.STUDENT, c.passengerId()))
                .expect(200);
        Card revoked = new Card(newCardId(), com.buscard.common.RsaKeys.generate1024(), c.passengerId());
        post(ADMIN, "/api/cards", cardBody(revoked.id(), revoked.publicKey(), Category.STUDENT, c.passengerId()))
                .expect(200);
        action(revoked.id(), "revoke").expect(200);

        put(ADMIN, "/api/passengers/" + c.passengerId(), passengerBody("Nguyễn Văn A", Category.NORMAL)).expect(200);
        for (Card k : new Card[] {c, second}) {
            Reply r = card(k.id());
            assertEquals("NORMAL", r.text("category"));
            assertTrue(r.at("categoryPendingOnChip").asBoolean());
            assertNotNull(audit("CARD_CATEGORY", k.id()));
        }
        assertEquals("STUDENT", card(revoked.id()).text("category"));
        assertFalse(card(revoked.id()).at("categoryPendingOnChip").asBoolean());
        assertEquals("STUDENT", card(spare.id()).text("category"));

        // bên phát hành giờ tính giá theo đối tượng ở backend
        signPass(KIOSK, c, SINGLE, 1, DAY.plusDays(30), 70_000, PASS_TIME, null).expect(409);
        signPass(KIOSK, c, SINGLE, 1, DAY.plusDays(30), 140_000, PASS_TIME, null).expect(200);

        // bộ đếm báo đối tượng chip cũ không thay đổi gì; chip đã cập nhật thì xóa dấu
        Map<String, Object> stale = Map.of("state", "ACTIVE", "lockReason", "NONE", "category", "STUDENT");
        for (String user : new String[] {KIOSK, ADMIN}) {
            Reply r = put(user, "/api/cards/" + c.id() + "/sync", stale).expect(200);
            assertEquals("NORMAL", r.text("category"));
            assertTrue(r.at("categoryPendingOnChip").asBoolean());
        }
        Reply done = put(KIOSK, "/api/cards/" + c.id() + "/sync",
                Map.of("state", "ACTIVE", "lockReason", "NONE", "category", "NORMAL")).expect(200);
        assertFalse(done.at("categoryPendingOnChip").asBoolean());
        assertEquals("NORMAL", done.text("category"));
    }

    @Test
    void offlineRidesAfterADowngradeAreFlaggedButNotBlacklisted() throws Exception {
        Card c = funded(Category.STUDENT, 100_000);
        // Q4: chuyến đi trong vòng 10 phút quanh thay đổi khớp với đối tượng nào cũng được, nên thay đổi được dời lùi 20 phút
        LocalDateTime before = LocalDateTime.now().minusMinutes(40).truncatedTo(ChronoUnit.MINUTES);
        put(ADMIN, "/api/passengers/" + c.passengerId(), passengerBody("Nguyễn Văn A", Category.NORMAL)).expect(200);
        backdate(c, "STUDENT", ChronoUnit.DAYS, 1);
        backdate(c, "NORMAL", ChronoUnit.MINUTES, 20);
        LocalDateTime after = LocalDateTime.now().plusMinutes(1).truncatedTo(ChronoUnit.MINUTES);

        // trước thay đổi thì giá học sinh là đúng
        assertNull(tx(c, 2, TxType.TAP_IN, 3_500, 96_500, 1, 101, before, 0).expect(200).text("anomaly"));
        // máy chưa biết thay đổi vẫn tính giá học sinh
        assertEquals("FARE_MISMATCH", tx(c, 3, TxType.TAP_IN, 3_500, 93_000, 1, 101, after, 0).expect(200)
                .text("anomaly"));
        assertNull(blacklistEntry(c.id()), "a student fare is not fraud for a card that was a student lately");
        // nhưng thấp hơn mọi giá vé thẻ được hưởng thì là gian lận
        assertEquals("FARE_MISMATCH", tx(c, 4, TxType.TAP_IN, 1_000, 92_000, 1, 101, after, 0).expect(200)
                .text("anomaly"));
        assertEquals("FRAUD", banSource(c));
    }

    @Test
    void anUpgradeMakesTheOldFareAnOverchargeOnly() throws Exception {
        Card c = funded(Category.NORMAL, 100_000);
        put(ADMIN, "/api/passengers/" + c.passengerId(), passengerBody("Nguyễn Văn A", Category.ELDERLY)).expect(200);
        backdate(c, "NORMAL", ChronoUnit.DAYS, 1); // Q4: ngoài khoảng ±10 phút quanh thay đổi
        backdate(c, "ELDERLY", ChronoUnit.MINUTES, 20);
        LocalDateTime after = LocalDateTime.now().plusMinutes(1).truncatedTo(ChronoUnit.MINUTES);
        assertEquals("FARE_MISMATCH", tx(c, 2, TxType.TAP_IN, 7_000, 93_000, 1, 101, after, 0).expect(200)
                .text("anomaly"));
        assertNull(tx(c, 3, TxType.TAP_IN, 0, 93_000, 1, 101, after, 0).expect(200).text("anomaly"));
        assertNull(blacklistEntry(c.id()));
    }
}
