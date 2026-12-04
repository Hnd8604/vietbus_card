package com.buscard.backend;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.buscard.common.CardConstants;
import com.buscard.common.CardConstants.Category;
import com.buscard.common.CardConstants.TxType;
import com.fasterxml.jackson.databind.JsonNode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import org.junit.jupiter.api.Test;

/** Tái hiện các lỗi của vòng kiểm định thứ ba (Q5), mỗi test viết trước khi sửa. */
class ThirdRoundApiTest extends ApiTestSupport {

    private static final int PASS = CardConstants.FLAG_PASS_USED;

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

    private static boolean has(String anomaly, String code) {
        return anomaly != null && java.util.List.of(anomaly.split(",")).contains(code);
    }

    // ------------------------------------------------------------------ P1

    /**
     * P1: một lần quẹt lên đồng hạng bị giấu (giá 0) xóa chuyến theo chặng đang mở trên máy đọc riêng của chủ thẻ, nên lần quẹt lên kế tiếp
     * không có tiền phạt; số tiền thiếu qua khoảng trống không thể đã trả cho lần quẹt xuống nào.
     */
    @Test
    void hiddenRecordCannotCloseAnOpenDistanceTripForFree() throws Exception {
        Card c = activeCard();
        topUp(c, 1, 100_000, 100_000).expect(200);                                         // #1
        LocalDateTime t = RECENT.plusMinutes(1);
        tx(c, 2, TxType.TAP_IN, 0, 100_000, 86, 8601, t, 0).expect(200);                   // #2 trực tuyến, r86
        // #3 máy đọc riêng: tapIn(1, 1, now, 0, 0, FLAT), bị giấu
        tx(c, 4, TxType.TAP_IN, 8_000, 92_000, 32, 3201, t.plusMinutes(2), 0).expect(200); // #4 máy đọc riêng, r32
        tx(c, 5, TxType.TAP_IN, 7_000, 85_000, 1, 101, t.plusMinutes(3), 0).expect(200);   // #5 trực tuyến, r1
        assertTrue(has(anomaly(c, 4), "FARE_MISMATCH"), "#4 " + anomaly(c, 4));
        assertEquals("FRAUD", banSource(c));
    }

    /** Trung thực: một lần quẹt xuống thật trong khoảng trống. */
    @Test
    void realTapOutInTheGapIsNotFraud() throws Exception {
        Card c = activeCard();
        topUp(c, 1, 100_000, 100_000).expect(200);
        LocalDateTime t = RECENT.plusMinutes(1);
        tx(c, 2, TxType.TAP_IN, 0, 100_000, 86, 8601, t, 0).expect(200);
        // #3 quẹt xuống 8601 -> 8603 giá 10.000, chưa gửi lên
        assertEquals("COUNTER_GAP", tx(c, 4, TxType.TAP_IN, 8_000, 82_000, 32, 3201, t.plusMinutes(2), 0)
                .expect(200).text("anomaly"));
        assertNull(blacklistEntry(c.id()));
        // lần quẹt xuống rẻ nhất (5.000) cũng khớp
        Card d = activeCard();
        topUp(d, 1, 100_000, 100_000).expect(200);
        tx(d, 2, TxType.TAP_IN, 0, 100_000, 86, 8601, t, 0).expect(200);
        assertEquals("COUNTER_GAP", tx(d, 4, TxType.TAP_IN, 8_000, 87_000, 32, 3201, t.plusMinutes(2), 0)
                .expect(200).text("anomaly"));
        assertNull(blacklistEntry(d.id()));
    }

    /** Trung thực: một lần quẹt xuống và một lần nạp trong khoảng trống; phiếu nạp đã được ký nhưng bản ghi còn thiếu. */
    @Test
    void topUpInTheGapIsAccountedFor() throws Exception {
        Card c = activeCard();
        topUp(c, 1, 10_000, 10_000).expect(200);
        LocalDateTime t = RECENT.plusMinutes(1);
        tx(c, 2, TxType.TAP_IN, 0, 10_000, 86, 8601, t, 0).expect(200);
        // #3 nạp 50.000 (đã ký), #4 quẹt xuống 10.000: cả hai còn thiếu; số dư trước #5 là 50.000
        authorizeTopUp(c, 50_000, t.plusMinutes(1));
        assertEquals("COUNTER_GAP", tx(c, 5, TxType.TAP_IN, 8_000, 42_000, 32, 3201, t.plusMinutes(3), 0)
                .expect(200).text("anomaly"));
        assertNull(blacklistEntry(c.id()));
        // không có phiếu thì cùng các con số đó nghĩa là đi miễn phí
        Card d = activeCard();
        topUp(d, 1, 10_000, 10_000).expect(200);
        tx(d, 2, TxType.TAP_IN, 0, 10_000, 86, 8601, t, 0).expect(200);
        // số dư tăng qua khoảng trống mà không có lần nạp nào được ký
        assertTrue(has(tx(d, 5, TxType.TAP_IN, 8_000, 42_000, 32, 3201, t.plusMinutes(3), 0).expect(200)
                .text("anomaly"), "FARE_MISMATCH"));
        assertEquals("FRAUD", banSource(d));
    }

    /** Trung thực: khoảng trống sau đó được lấp bằng lần quẹt xuống thật; không có gì bị gắn cờ hay bị cấm. */
    @Test
    void gapFilledLaterLeavesAnHonestCardAlone() throws Exception {
        Card c = activeCard();
        topUp(c, 1, 100_000, 100_000).expect(200);
        LocalDateTime t = RECENT.plusMinutes(1);
        tx(c, 2, TxType.TAP_IN, 0, 100_000, 86, 8601, t, 0).expect(200);
        tx(c, 4, TxType.TAP_IN, 8_000, 82_000, 32, 3201, t.plusMinutes(2), 0).expect(200);
        assertNull(tx(c, 3, TxType.TAP_OUT, 10_000, 90_000, 86, 8603, t.plusMinutes(1), 0).expect(200)
                .text("anomaly"));
        assertNull(anomaly(c, 4));
        assertNull(blacklistEntry(c.id()));
    }

    /** Chuyến theo chặng bằng vé tháng không cần lần quẹt xuống trả tiền. */
    @Test
    void passCoveringTheOpenTripNeedsNoMoneyInTheGap() throws Exception {
        Card c = activeCard();
        topUp(c, 1, 500_000, 500_000).expect(200);
        buyPass(c, 2, 1, 86, 250_000, 250_000, PASS_TIME.toLocalDate().plusDays(30)).expect(200);
        LocalDateTime t = PASS_TIME.plusMinutes(1);
        tx(c, 3, TxType.TAP_IN, 0, 250_000, 86, 8601, t, PASS).expect(200);
        // #4 quẹt xuống bằng vé tháng (0) còn thiếu
        assertEquals("COUNTER_GAP", tx(c, 5, TxType.TAP_IN, 8_000, 242_000, 32, 3201, t.plusMinutes(2), 0)
                .expect(200).text("anomaly"));
        assertNull(blacklistEntry(c.id()));
    }

    /** Thẻ người cao tuổi đi miễn phí, nên không số tiền nào qua khoảng trống là quá nhỏ. */
    @Test
    void freeCategoryNeverFailsTheGapRule() throws Exception {
        Card c = activeCard(Category.ELDERLY);
        LocalDateTime t = RECENT.plusMinutes(1);
        tx(c, 1, TxType.TAP_IN, 0, 0, 86, 8601, t, 0).expect(200);
        assertEquals("COUNTER_GAP", tx(c, 3, TxType.TAP_IN, 0, 0, 32, 3201, t.plusMinutes(2), 0).expect(200)
                .text("anomaly"));
        assertNull(blacklistEntry(c.id()));
    }

    // ------------------------------------------------------------------ P2

    /** P2: vé tháng mua ngay sau nửa đêm, dùng trên máy có đồng hồ chỉ 23:58 hôm trước. */
    @Test
    void slowClockJustBeforeThePurchaseIsFlaggedNotFraud() throws Exception {
        Card c = activeCard();
        topUp(c, 1, 500_000, 500_000).expect(200);
        LocalDateTime bought = LocalDate.now().atTime(0, 5);
        signPass(KIOSK, c, 1, 1, bought.toLocalDate().plusDays(30), 140_000, bought, null).expect(200);
        tx(c, 2, TxType.BUY_PASS, 140_000, 360_000, 1, 0, bought, 1).expect(200);
        LocalDateTime slow = bought.toLocalDate().minusDays(1).atTime(23, 58);
        assertEquals("PASS_NOT_FOUND", tx(c, 3, TxType.TAP_IN, 0, 360_000, 1, 101, slow, PASS).expect(200)
                .text("anomaly"));
        assertNull(blacklistEntry(c.id()));
        // sớm hơn lần mua quá 15 phút vẫn là gian lận
        Card d = activeCard();
        topUp(d, 1, 500_000, 500_000).expect(200);
        signPass(KIOSK, d, 1, 1, bought.toLocalDate().plusDays(30), 140_000, bought, null).expect(200);
        tx(d, 2, TxType.BUY_PASS, 140_000, 360_000, 1, 0, bought, 1).expect(200);
        assertEquals("PASS_NOT_FOUND", tx(d, 3, TxType.TAP_IN, 0, 360_000, 1, 101, bought.minusMinutes(16), PASS)
                .expect(200).text("anomaly"));
        assertEquals("FRAUD", banSource(d));
    }
}
