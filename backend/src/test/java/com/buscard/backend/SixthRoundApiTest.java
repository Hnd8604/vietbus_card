package com.buscard.backend;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.buscard.backend.spec.MutableClock;
import com.buscard.backend.spec.SpecClockConfig;
import com.buscard.common.CardConstants;
import com.buscard.common.CardConstants.TxType;
import com.fasterxml.jackson.databind.JsonNode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpMethod;

/**
 * Tái hiện các lỗi của vòng kiểm định thứ sáu (Q9), mỗi test viết trước khi sửa: máy chạy nhanh vào
 * ngày cuối của vé tháng (R6-1), và lần quẹt xuống quá nửa đêm đến trước lần quẹt lên (R6-2).
 */
@Import(SpecClockConfig.class)
class SixthRoundApiTest extends ApiTestSupport {

    private static final int PASS = CardConstants.FLAG_PASS_USED;

    @Autowired
    private MutableClock clock;

    @AfterEach
    void resetClock() {
        clock.reset();
    }

    // ------------------------------------------------------------------ hàm hỗ trợ

    /** Đăng nhập theo đồng hồ hiện tại (có thể đang đóng băng), để token hợp lệ tại thời điểm đó. */
    private String fresh(String user) throws Exception {
        return login(user, user + "123").expect(200).text("token");
    }

    private Reply postNow(Card card, long counter, TxType type, long amount, long balanceAfter, int route, int station,
                       LocalDateTime time, int flags) throws Exception {
        return callWithToken(fresh(TERMINAL), HttpMethod.POST, "/api/transactions",
                signed(card, raw(card, counter, type, amount, balanceAfter, route, station, time, flags)));
    }

    private String anomaly(Card c, long counter) throws Exception {
        for (JsonNode t : callWithToken(fresh(ADMIN), HttpMethod.GET, "/api/transactions/card/" + c.id(), null)
                .expect(200).body()) {
            if (t.path("txCounter").asLong() == counter) {
                return t.path("anomaly").isNull() ? null : t.path("anomaly").asText();
            }
        }
        throw new AssertionError("no tx " + counter);
    }

    private String banSource(Card c) throws Exception {
        for (JsonNode e : callWithToken(fresh(TERMINAL), HttpMethod.GET, "/api/blacklist", null).expect(200)
                .body()) {
            if (e.path("cardId").asText().equals(c.id())) {
                return e.path("source").asText();
            }
        }
        return null;
    }

    private static boolean has(String anomaly, String code) {
        return anomaly != null && List.of(anomaly.split(",")).contains(code);
    }

    /**
     * Thẻ được nạp 500 000 một giờ trước {@code bought}, rồi mua vé liên tuyến (280 000, có chữ ký bên phát hành)
     * lúc {@code bought} có hạn đến {@code expiry}: số dư 220 000 sau bộ đếm 2.
     */
    private Card passCard(LocalDateTime bought, LocalDate expiry) throws Exception {
        Card c = activeCard();
        authorizeTopUp(c, 500_000, bought.minusHours(1));
        tx(c, 1, TxType.TOP_UP, 500_000, 500_000, 0, 0, bought.minusHours(1), 0).expect(200);
        signPass(KIOSK, c, 2, 0, expiry, 280_000, bought, null).expect(200);
        assertNull(tx(c, 2, TxType.BUY_PASS, 280_000, 220_000, 0, 0, bought, 2).expect(200).text("anomaly"));
        return c;
    }

    /** Ngày cuối của vé tháng mua 25 ngày trước: lùi năm ngày. */
    private static LocalDate lastDay() {
        return LocalDate.now().minusDays(5);
    }

    private static LocalDateTime boughtFor(LocalDate lastDay) {
        return lastDay.minusDays(20).atTime(10, 0);
    }

    // ------------------------------------------------------------------ R6-1: máy chạy nhanh lúc vé hết hạn

    /**
     * Máy A chạy nhanh 20 phút và ngoại tuyến: lúc 23:50 ngày cuối nó ghi 00:10 ngày hôm sau và
     * trừ tiền vé (trung thực theo đồng hồ của nó). Lúc 23:55 máy B, đúng giờ, cho đi bằng vé tháng.
     */
    @Test
    void fastTerminalOnThePassLastDayIsNotFraud() throws Exception {
        LocalDate e = lastDay();
        Card c = passCard(boughtFor(e), e);
        assertNull(tx(c, 3, TxType.TAP_IN, 7_000, 213_000, 1, 101, e.plusDays(1).atTime(0, 10), 0).expect(200)
                .text("anomaly"));
        String a4 = tx(c, 4, TxType.TAP_IN, 0, 213_000, 32, 3201, e.atTime(23, 55), PASS).expect(200)
                .text("anomaly");
        assertTrue(has(a4, "PASS_NOT_FOUND"), "#4 " + a4);
        assertFalse(has(a4, "TIME_REGRESSION"), "#4 " + a4);
        assertNull(banSource(c));
    }

    /** Tương tự, với bản ghi của B đến trước (khoảng trống) và bản ghi của A lấp khoảng trống sau đó. */
    @Test
    void fastTerminalArrivingOutOfOrderIsNotFraud() throws Exception {
        LocalDate e = lastDay();
        Card c = passCard(boughtFor(e), e);
        String first = tx(c, 4, TxType.TAP_IN, 0, 213_000, 32, 3201, e.atTime(23, 55), PASS).expect(200)
                .text("anomaly");
        assertFalse(has(first, "PASS_NOT_FOUND"), "#4 " + first);
        assertNull(banSource(c));
        assertNull(tx(c, 3, TxType.TAP_IN, 7_000, 213_000, 1, 101, e.plusDays(1).atTime(0, 10), 0).expect(200)
                .text("anomaly"));
        String after = anomaly(c, 4);
        assertTrue(has(after, "PASS_NOT_FOUND"), "#4 " + after);
        assertNull(banSource(c));
    }

    /** Với đồng hồ server đang chạy: B gửi lúc 23:56 ngày cuối, A tải lên lúc 08:00 sáng hôm sau. */
    @Test
    void fastTerminalWithTheServerClockRunningIsNotFraud() throws Exception {
        LocalDate e = LocalDate.now().plusDays(3);
        Card c = passCard(RECENT, e);
        clock.freezeAt(e.atTime(23, 56));
        assertFalse(has(postNow(c, 4, TxType.TAP_IN, 0, 213_000, 32, 3201, e.atTime(23, 55), PASS).expect(200)
                .text("anomaly"), "PASS_NOT_FOUND"));
        assertNull(banSource(c));
        clock.freezeAt(e.plusDays(1).atTime(8, 0));
        postNow(c, 3, TxType.TAP_IN, 7_000, 213_000, 1, 101, e.plusDays(1).atTime(0, 10), 0).expect(200);
        String after = anomaly(c, 4);
        assertTrue(has(after, "PASS_NOT_FOUND"), "#4 " + after);
        assertNull(banSource(c));
    }

    /**
     * Chuyến theo chặng trên máy chạy nhanh: lên lúc 23:40 ngày cuối (vé tháng), xuống lúc 00:05 hôm sau
     * (miễn phí theo ngày lên xe); rồi B đúng giờ lúc 23:55.
     */
    @Test
    void fastTerminalDistanceTripThenOnTimeRideIsNotFraud() throws Exception {
        LocalDate e = lastDay();
        Card c = passCard(boughtFor(e), e);
        assertNull(tx(c, 3, TxType.TAP_IN, 0, 220_000, 86, 8601, e.atTime(23, 40), PASS).expect(200)
                .text("anomaly"));
        assertNull(tx(c, 4, TxType.TAP_OUT, 0, 220_000, 86, 8607, e.plusDays(1).atTime(0, 5), PASS).expect(200)
                .text("anomaly"));
        String a5 = tx(c, 5, TxType.TAP_IN, 0, 220_000, 1, 101, e.atTime(23, 55), PASS).expect(200)
                .text("anomaly");
        assertTrue(has(a5, "PASS_NOT_FOUND"), "#5 " + a5);
        assertNull(banSource(c));
    }

    /** Máy nhanh 7 giờ (sai múi giờ), ngoại tuyến: chuyến đi lúc 18:00 hiện là 01:00 hôm sau. */
    @Test
    void terminalSevenHoursAheadIsNotFraud() throws Exception {
        LocalDate e = lastDay();
        Card c = passCard(boughtFor(e), e);
        tx(c, 3, TxType.TAP_IN, 7_000, 213_000, 1, 101, e.plusDays(1).atTime(1, 0), 0).expect(200);
        String a4 = tx(c, 4, TxType.TAP_IN, 0, 213_000, 32, 3201, e.atTime(20, 0), PASS).expect(200)
                .text("anomaly");
        assertTrue(has(a4, "PASS_NOT_FOUND"), "#4 " + a4);
        assertNull(banSource(c));
    }

    /**
     * Máy chạy nhanh khiến lần lên xe theo chặng trông muộn, và lần quẹt xuống miễn phí của nó bị giữ lại: lần quẹt xuống có thể
     * đã miễn phí theo ngày lên xe, nên tiền qua khoảng trống không bị thiếu.
     */
    @Test
    void fastTerminalBeforeAFreeTapOutInAGapIsNotFraud() throws Exception {
        LocalDate e = lastDay();
        Card c = passCard(boughtFor(e), e);
        tx(c, 3, TxType.TAP_IN, 7_000, 213_000, 1, 101, e.plusDays(1).atTime(0, 10), 0).expect(200);
        tx(c, 4, TxType.TAP_IN, 0, 213_000, 86, 8601, e.atTime(23, 55), PASS).expect(200);
        // #5: quẹt xuống trên tuyến 86 lúc 00:20, miễn phí theo ngày lên xe, chưa tải lên
        String a6 = tx(c, 6, TxType.TAP_IN, 7_000, 206_000, 1, 101, e.plusDays(1).atTime(0, 40), 0).expect(200)
                .text("anomaly");
        assertFalse(has(a6, "FARE_MISMATCH"), "#6 " + a6);
        assertNull(banSource(c));
    }

    /** Đối chứng: chuyến đi bằng vé tháng ghi ngày sớm hơn quá 24 giờ so với bản ghi thẻ tạo trước đó vẫn là gian lận. */
    @Test
    void passRideDatedBackMoreThanADayIsStillFraud() throws Exception {
        LocalDate e = lastDay();
        Card c = passCard(boughtFor(e), e);
        tx(c, 3, TxType.TAP_IN, 7_000, 213_000, 1, 101, e.plusDays(1).atTime(23, 55), 0).expect(200);
        String a4 = tx(c, 4, TxType.TAP_IN, 0, 213_000, 32, 3201, e.atTime(23, 0), PASS).expect(200)
                .text("anomaly");
        assertTrue(has(a4, "PASS_NOT_FOUND"), "#4 " + a4);
        assertTrue(has(a4, "TIME_REGRESSION"), "#4 " + a4);
        assertEquals("FRAUD", banSource(c));
    }

    /** Đối chứng: chuyến đi vé tháng chưa từng bao phủ vẫn là gian lận, dù đồng hồ lệch nhau ít đến đâu. */
    @Test
    void passRideAfterTheLastDayIsStillFraud() throws Exception {
        LocalDate e = lastDay();
        Card c = passCard(boughtFor(e), e);
        tx(c, 3, TxType.TAP_IN, 7_000, 213_000, 1, 101, e.plusDays(1).atTime(0, 10), 0).expect(200);
        String a4 = tx(c, 4, TxType.TAP_IN, 0, 213_000, 32, 3201, e.plusDays(1).atTime(0, 5), PASS).expect(200)
                .text("anomaly");
        assertTrue(has(a4, "PASS_NOT_FOUND"), "#4 " + a4);
        assertEquals("FRAUD", banSource(c));
    }

    // ------------------------------------------------------------------ R6-2: quẹt xuống lúc nửa đêm đến trước lần quẹt lên

    /**
     * Lên tuyến 86 lúc 23:50 ngày cuối của vé tháng, xuống lúc 00:10 hôm sau (miễn phí theo ngày lên xe);
     * lần quẹt xuống đến backend trước.
     */
    @Test
    void midnightTapOutBeforeItsTapInIsNotFraud() throws Exception {
        LocalDate e = lastDay();
        Card c = passCard(boughtFor(e), e);
        String first = tx(c, 4, TxType.TAP_OUT, 0, 220_000, 86, 8607, e.plusDays(1).atTime(0, 10), PASS)
                .expect(200).text("anomaly");
        assertFalse(has(first, "PASS_NOT_FOUND"), "#4 " + first);
        assertNull(banSource(c));
        assertNull(tx(c, 3, TxType.TAP_IN, 0, 220_000, 86, 8601, e.atTime(23, 50), PASS).expect(200)
                .text("anomaly"));
        assertNull(anomaly(c, 4));
        assertNull(banSource(c));
    }

    /** Đối chứng: lần quẹt lên đến sau và cho thấy chuyến bắt đầu sau khi vé hết hạn: được xét lại, bị bắt. */
    @Test
    void midnightTapOutWhoseTapInWasAfterExpiryIsFraudOnceItArrives() throws Exception {
        LocalDate e = lastDay();
        Card c = passCard(boughtFor(e), e);
        String first = tx(c, 4, TxType.TAP_OUT, 0, 220_000, 86, 8607, e.plusDays(1).atTime(0, 10), PASS)
                .expect(200).text("anomaly");
        assertFalse(has(first, "PASS_NOT_FOUND"), "#4 " + first);
        assertNull(banSource(c));
        tx(c, 3, TxType.TAP_IN, 0, 220_000, 86, 8601, e.plusDays(1).atTime(0, 2), 0).expect(200);
        String after = anomaly(c, 4);
        assertTrue(has(after, "PASS_NOT_FOUND"), "#4 " + after);
        assertEquals("FRAUD", banSource(c));
    }

    /** Đối chứng: lần quẹt xuống đơn lẻ hơn 24 giờ sau ngày cuối của vé không có lần lên xe nào vé có thể bao phủ. */
    @Test
    void loneTapOutMoreThanADayAfterExpiryIsFraud() throws Exception {
        LocalDate e = lastDay();
        Card c = passCard(boughtFor(e), e);
        String a4 = tx(c, 4, TxType.TAP_OUT, 0, 220_000, 86, 8607, e.plusDays(2).atTime(0, 10), PASS)
                .expect(200).text("anomaly");
        assertTrue(has(a4, "PASS_NOT_FOUND"), "#4 " + a4);
        assertEquals("FRAUD", banSource(c));
    }
}
