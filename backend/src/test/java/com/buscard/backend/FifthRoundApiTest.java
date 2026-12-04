package com.buscard.backend;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.buscard.backend.spec.MutableClock;
import com.buscard.backend.spec.SpecClockConfig;
import com.buscard.common.CardConstants;
import com.buscard.common.CardConstants.Category;
import com.buscard.common.CardConstants.TxType;
import com.fasterxml.jackson.databind.JsonNode;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpMethod;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Tái hiện các lỗi của vòng kiểm định thứ năm (Q7), mỗi test viết trước khi sửa: bản ghi lùi ngày quá
 * cửa sổ đối soát (N1), chuyến đi có trạm chỉ tồn tại ở các cấu hình tuyến khác nhau (N2), loại chuyến đi
 * trên tuyến đã đổi cách tính tiền (N3), và mã tuyến của tuyến đã xóa hoặc được tạo lại trong báo cáo (N5).
 */
@Import(SpecClockConfig.class)
class FifthRoundApiTest extends ApiTestSupport {

    private static final int PENALTY = CardConstants.FLAG_PENALTY;

    @Autowired
    private MutableClock clock;
    @Autowired
    private JdbcTemplate jdbc;

    @AfterEach
    void resetClock() {
        clock.reset();
    }

    // ------------------------------------------------------------------ hàm hỗ trợ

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
        return anomaly != null && List.of(anomaly.split(",")).contains(code);
    }

    private List<JsonNode> trips(Card c) throws Exception {
        List<JsonNode> result = new ArrayList<>();
        get(ADMIN, "/api/trips?cardId=" + c.id()).expect(200).at("items").forEach(result::add);
        return result;
    }

    private JsonNode trip(Card c, int route) throws Exception {
        return trips(c).stream().filter(t -> t.path("routeId").asInt() == route).findFirst()
                .orElseThrow(() -> new AssertionError("no trip on route " + route));
    }

    private static Map<String, Object> route(int id, String code, String mode, long base, long perStation, long max,
                                             int... stations) {
        Map<String, Object> m = new HashMap<>(Map.of("routeId", id, "code", code, "name", "Tuyến Q7 " + id,
                "mode", mode, "baseFare", base, "farePerStation", perStation, "maxFare", max,
                "monthlyPassPrice", 100_000));
        List<Map<String, Object>> list = new ArrayList<>();
        for (int i = 0; i < stations.length; i++) {
            list.add(Map.of("stationId", stations[i], "sequenceOrder", i + 1, "name", "Trạm " + stations[i]));
        }
        m.put("stations", list);
        return m;
    }

    private static Map<String, Object> route(int id, String mode, long base, long perStation, long max,
                                             int... stations) {
        return route(id, "R" + id, mode, base, perStation, max, stations);
    }

    /** Token admin cấp khi đồng hồ ở {@code when}; đồng hồ giữ nguyên ở đó cho đến khi đặt lại. */
    private String adminAt(LocalDateTime when) throws Exception {
        clock.freezeAt(when);
        return login(ADMIN, ADMIN + "123").expect(200).text("token");
    }

    /** Tuyến tạo lúc {@code created} và đổi thành {@code v2} lúc {@code changed}. */
    private int routeChangedAt(LocalDateTime created, LocalDateTime changed, Map<String, Object> v1,
                               Map<String, Object> v2) throws Exception {
        int id = (Integer) v1.get("routeId");
        callWithToken(adminAt(created), HttpMethod.POST, "/api/routes", v1).expect(200);
        callWithToken(adminAt(changed), HttpMethod.PUT, "/api/routes/" + id, v2).expect(200);
        clock.reset();
        return id;
    }

    private static LocalDateTime now() {
        return LocalDateTime.now().truncatedTo(ChronoUnit.MINUTES);
    }

    private long fare86(Category category, int from, int to) throws Exception {
        return get(TERMINAL, "/api/fares/quote?routeId=86&category=" + category + "&fromStationId=" + from
                + "&toStationId=" + to).expect(200).num("fare");
    }

    // ------------------------------------------------------------------ N1: thời gian bản ghi bị lùi

    /** Giá theo chặng tăng 40 ngày trước; lần quẹt xuống ghi lùi 45 ngày để được tính theo bảng cũ. */
    @Test
    void backdatedTapOutAtTheOldFareIsFraud() throws Exception {
        int id = newRouteId();
        routeChangedAt(now().minusDays(60), now().minusDays(40),
                route(id, "DISTANCE", 5_000, 1_000, 12_000, 1, 2, 3, 4, 5),
                route(id, "DISTANCE", 6_000, 1_500, 15_000, 1, 2, 3, 4, 5));
        LocalDateTime t = RECENT.plusMinutes(1);

        Card c = activeCard();
        topUp(c, 1, 100_000, 100_000).expect(200);
        tx(c, 2, TxType.TAP_IN, 0, 100_000, id, 1, t, 0).expect(200);
        String a3 = tx(c, 3, TxType.TAP_OUT, 9_000, 91_000, id, 5, now().minusDays(45), 0).expect(200)
                .text("anomaly");
        assertTrue(has(a3, "FARE_MISMATCH"), "#3 " + a3);
        assertTrue(has(a3, "TIME_REGRESSION"), "#3 " + a3);
        assertEquals("FRAUD", banSource(c));
        assertNotNull(audit("TIME_REGRESSION", c.id()));
        // chuyến đi và doanh thu vẫn dùng thời gian trong bản ghi
        JsonNode trip = trip(c, id);
        assertEquals(now().minusDays(45).toString(), trip.path("alightTime").asText().substring(0, 16));

        // đối chứng: cùng giá vé với thời gian trung thực
        Card d = activeCard();
        topUp(d, 1, 100_000, 100_000).expect(200);
        tx(d, 2, TxType.TAP_IN, 0, 100_000, id, 1, t, 0).expect(200);
        String b3 = tx(d, 3, TxType.TAP_OUT, 9_000, 91_000, id, 5, t.plusMinutes(20), 0).expect(200).text("anomaly");
        assertTrue(has(b3, "FARE_MISMATCH"), "#3 " + b3);
        assertFalse(has(b3, "TIME_REGRESSION"), "#3 " + b3);
        assertEquals("FRAUD", banSource(d));
    }

    /** Lần quẹt lên bị lùi ngày trả tiền phạt chuyến quên quẹt theo giá tối đa của bảng cũ. */
    @Test
    void backdatedPenaltyAtTheOldMaximumIsFraud() throws Exception {
        int id = newRouteId();
        routeChangedAt(now().minusDays(60), now().minusDays(40),
                route(id, "DISTANCE", 5_000, 1_000, 12_000, 1, 2, 3, 4, 5),
                route(id, "DISTANCE", 6_000, 1_500, 15_000, 1, 2, 3, 4, 5));
        LocalDateTime t = RECENT.plusMinutes(1);
        Card c = activeCard();
        topUp(c, 1, 100_000, 100_000).expect(200);
        tx(c, 2, TxType.TAP_IN, 0, 100_000, id, 1, t, 0).expect(200);
        String a3 = tx(c, 3, TxType.TAP_IN, 7_000 + 12_000, 81_000, 1, 101, now().minusDays(45), PENALTY)
                .expect(200).text("anomaly");
        assertTrue(has(a3, "FARE_MISMATCH"), "#3 " + a3);
        assertTrue(has(a3, "TIME_REGRESSION"), "#3 " + a3);
        assertEquals("FRAUD", banSource(c));
        // tiền phạt là mức tối đa mới khi bản ghi trung thực
        Card d = activeCard();
        topUp(d, 1, 100_000, 100_000).expect(200);
        tx(d, 2, TxType.TAP_IN, 0, 100_000, id, 1, t, 0).expect(200);
        assertNull(tx(d, 3, TxType.TAP_IN, 7_000 + 15_000, 78_000, 1, 101, t.plusMinutes(30), PENALTY)
                .expect(200).text("anomaly"));
        assertNull(blacklistEntry(d.id()));
    }

    /** Học sinh bị hạ đối tượng 60 ngày trước: lần quẹt xuống ghi lùi 61 ngày với giá học sinh. */
    @Test
    void backdatedTapOutDoesNotBringBackAnOldCategory() throws Exception {
        long normal = fare86(Category.NORMAL, 8601, 8607);
        LocalDateTime t = RECENT.plusMinutes(1);
        Card c = downgradedStudent();
        tx(c, 2, TxType.TAP_IN, 0, 100_000, 86, 8601, t, 0).expect(200);
        String a3 = tx(c, 3, TxType.TAP_OUT, normal / 2, 100_000 - normal / 2, 86, 8607, now().minusDays(61), 0)
                .expect(200).text("anomaly");
        assertTrue(has(a3, "FARE_MISMATCH"), "#3 " + a3);
        assertTrue(has(a3, "TIME_REGRESSION"), "#3 " + a3);
        assertEquals("FRAUD", banSource(c));

        // giá thường với cùng thời gian bị lùi là đúng: chỉ gắn cờ thời gian
        Card d = downgradedStudent();
        tx(d, 2, TxType.TAP_IN, 0, 100_000, 86, 8601, t, 0).expect(200);
        assertEquals("TIME_REGRESSION", tx(d, 3, TxType.TAP_OUT, normal, 100_000 - normal, 86, 8607,
                now().minusDays(61), 0).expect(200).text("anomaly"));
        assertNull(blacklistEntry(d.id()));
    }

    private Card downgradedStudent() throws Exception {
        Card c = activeCard(Category.STUDENT);
        topUp(c, 1, 100_000, 100_000).expect(200);
        put(ADMIN, "/api/passengers/" + c.passengerId(), passengerBody("Nguyễn Văn A", Category.NORMAL)).expect(200);
        jdbc.update("update card_category_history set since = ? where card_id = ? and category = ?",
                Timestamp.from(Instant.now().minus(400, ChronoUnit.DAYS)), c.id(), "STUDENT");
        jdbc.update("update card_category_history set since = ? where card_id = ? and category = ?",
                Timestamp.from(Instant.now().minus(60, ChronoUnit.DAYS)), c.id(), "NORMAL");
        return c;
    }

    /** Đồng hồ máy lệch chút ít: bản ghi cũ hơn bản trước vài phút hoặc vài giờ là bình thường. */
    @Test
    void honestClockSkewIsNotFlagged() throws Exception {
        long fare = fare86(Category.NORMAL, 8601, 8603);
        LocalDateTime t = RECENT.plusMinutes(1);
        Card c = activeCard();
        topUp(c, 1, 100_000, 100_000).expect(200);
        assertNull(tx(c, 2, TxType.TAP_IN, 0, 100_000, 86, 8601, t, 0).expect(200).text("anomaly"));
        // quẹt xuống trên xe có đồng hồ chậm 5 phút so với xe lúc lên
        assertNull(tx(c, 3, TxType.TAP_OUT, fare, 100_000 - fare, 86, 8603, t.minusMinutes(5), 0).expect(200)
                .text("anomaly"));
        // một máy chậm 23 giờ
        assertNull(tx(c, 4, TxType.TAP_IN, 7_000, 93_000 - fare, 1, 101, t.minusHours(23), 0).expect(200)
                .text("anomaly"));
        assertNull(blacklistEntry(c.id()));
        assertEquals("COMPLETED", trip(c, 86).path("status").asText());
        // chậm hơn 24 giờ bị gắn cờ, nhưng giá đúng thì không phải gian lận
        assertEquals("TIME_REGRESSION", tx(c, 5, TxType.TAP_IN, 7_000, 86_000 - fare, 1, 101, t.minusHours(25), 0)
                .expect(200).text("anomaly"));
        assertNull(blacklistEntry(c.id()));
    }

    /** Cùng các chuyến đi lệch giờ đó đến sai thứ tự vẫn cho cùng kết quả. */
    @Test
    void honestClockSkewArrivingOutOfOrderIsNotFlagged() throws Exception {
        long fare = fare86(Category.NORMAL, 8601, 8603);
        LocalDateTime t = RECENT.plusMinutes(1);
        Card c = activeCard();
        topUp(c, 1, 100_000, 100_000).expect(200);
        tx(c, 3, TxType.TAP_OUT, fare, 100_000 - fare, 86, 8603, t.minusMinutes(5), 0).expect(200);
        tx(c, 2, TxType.TAP_IN, 0, 100_000, 86, 8601, t, 0).expect(200);
        assertNull(anomaly(c, 2));
        assertNull(anomaly(c, 3));
        assertNull(blacklistEntry(c.id()));
        JsonNode trip = trip(c, 86);
        assertEquals("COMPLETED", trip.path("status").asText());
        assertEquals(fare, trip.path("fare").asLong());
    }

    /**
     * Lần quẹt xuống bị lùi ngày đến trước các bản ghi đi trước nó được xét theo thời gian của chính nó; khi một bản ghi
     * trước đó đến, nó được xét lại theo thời gian muộn hơn.
     */
    @Test
    void lateEarlierRecordMovesTheReconciliationTime() throws Exception {
        int id = newRouteId();
        routeChangedAt(now().minusDays(60), now().minusDays(40),
                route(id, "DISTANCE", 5_000, 1_000, 12_000, 1, 2, 3, 4, 5),
                route(id, "DISTANCE", 6_000, 1_500, 15_000, 1, 2, 3, 4, 5));
        LocalDateTime t = RECENT.plusMinutes(1);
        Card c = activeCard();
        // #3 đến trước: chưa biết gì trước đó, nên thời gian của chính nó quyết định, và bảng cũ đã tính giá nó
        String a3 = tx(c, 3, TxType.TAP_OUT, 9_000, 91_000, id, 5, now().minusDays(45), 0).expect(200)
                .text("anomaly");
        assertFalse(has(a3, "TIME_REGRESSION"), "#3 " + a3);
        assertNull(blacklistEntry(c.id()));
        // lần quẹt lên hôm nay đến: #3 được xét lại quanh hôm nay
        tx(c, 2, TxType.TAP_IN, 0, 100_000, id, 1, t, 0).expect(200);
        String again = anomaly(c, 3);
        assertTrue(has(again, "FARE_MISMATCH"), "#3 " + again);
        assertTrue(has(again, "TIME_REGRESSION"), "#3 " + again);
        assertEquals("FRAUD", banSource(c));
    }

    /** Trạm 4 bị thay 40 ngày trước: lần quẹt xuống tại đó ghi lùi đến ngay sau khi thay vẫn là trạm không xác định. */
    @Test
    void backdatingDoesNotBringBackARetiredStop() throws Exception {
        int id = newRouteId();
        routeChangedAt(now().minusDays(60), now().minusDays(40),
                route(id, "DISTANCE", 5_000, 1_000, 12_000, 1, 2, 3, 4),
                route(id, "DISTANCE", 5_000, 1_000, 12_000, 1, 2, 3, 5));
        LocalDateTime t = RECENT.plusMinutes(1);
        Card c = activeCard();
        topUp(c, 1, 100_000, 100_000).expect(200);
        tx(c, 2, TxType.TAP_IN, 0, 100_000, id, 5, t, 0).expect(200);
        String a3 = tx(c, 3, TxType.TAP_OUT, 0, 100_000, id, 4, now().minusDays(40).plusHours(1), 0).expect(200)
                .text("anomaly");
        assertTrue(has(a3, "UNKNOWN_STOP"), "#3 " + a3);
        assertTrue(has(a3, "TIME_REGRESSION"), "#3 " + a3);
        assertEquals("FRAUD", banSource(c));
        assertTrue(!"COMPLETED".equals(trip(c, id).path("status").asText()));
    }

    /** Vé tháng hết hạn 10 ngày trước: chuyến đi ghi lùi vào thời hạn vé sau một chuyến đi hôm nay. */
    @Test
    void backdatingDoesNotRideOnAnExpiredPass() throws Exception {
        LocalDateTime bought = now().minusDays(40);
        Card c = activeCard();
        authorizeTopUp(c, 500_000, bought.minusHours(1));
        tx(c, 1, TxType.TOP_UP, 500_000, 500_000, 0, 0, bought.minusHours(1), 0).expect(200);
        signPass(KIOSK, c, 1, 1, bought.toLocalDate().plusDays(30), 140_000, bought, null).expect(200);
        tx(c, 2, TxType.BUY_PASS, 140_000, 360_000, 1, 0, bought, 1).expect(200);
        LocalDateTime t = RECENT.plusMinutes(1);
        assertNull(tx(c, 3, TxType.TAP_IN, 7_000, 353_000, 1, 101, t, 0).expect(200).text("anomaly"));
        String a4 = tx(c, 4, TxType.TAP_IN, 0, 353_000, 1, 101, now().minusDays(15), CardConstants.FLAG_PASS_USED)
                .expect(200).text("anomaly");
        assertTrue(has(a4, "PASS_NOT_FOUND"), "#4 " + a4);
        assertTrue(has(a4, "TIME_REGRESSION"), "#4 " + a4);
        assertEquals("FRAUD", banSource(c));

        // đối chứng: cùng chuyến đi ghi ngày trung thực trong thời hạn vé, trước nó không có gì muộn hơn
        Card d = activeCard();
        authorizeTopUp(d, 500_000, bought.minusHours(1));
        tx(d, 1, TxType.TOP_UP, 500_000, 500_000, 0, 0, bought.minusHours(1), 0).expect(200);
        signPass(KIOSK, d, 1, 1, bought.toLocalDate().plusDays(30), 140_000, bought, null).expect(200);
        tx(d, 2, TxType.BUY_PASS, 140_000, 360_000, 1, 0, bought, 1).expect(200);
        assertNull(tx(d, 3, TxType.TAP_IN, 0, 360_000, 1, 101, now().minusDays(15), CardConstants.FLAG_PASS_USED)
                .expect(200).text("anomaly"));
        assertNull(blacklistEntry(d.id()));
    }

    /**
     * Bản ghi ghi ngày ở tương lai chỉ được tính đến lúc nhận, nên các bản ghi trung thực sau nó không bị
     * gắn cờ {@code TIME_REGRESSION} cũng không bị xét quanh ngày tương lai.
     */
    @Test
    void aFutureDatedRecordDoesNotDragTheRecordsAfterIt() throws Exception {
        LocalDateTime t = RECENT.plusMinutes(1);
        Card c = activeCard();
        topUp(c, 1, 100_000, 100_000).expect(200);
        assertEquals("FUTURE_TIME", tx(c, 2, TxType.TAP_IN, 7_000, 93_000, 1, 101, now().plusYears(1), 0)
                .expect(200).text("anomaly"));
        assertNull(tx(c, 3, TxType.TAP_IN, 7_000, 86_000, 1, 101, t.plusMinutes(30), 0).expect(200)
                .text("anomaly"));
        assertNull(blacklistEntry(c.id()));
    }

    // ------------------------------------------------------------------ N2: trạm ở các cấu hình khác nhau

    /** Trạm 4 được thay bằng trạm 5: lên ở trạm mới và xuống ở trạm cũ, không mất tiền. */
    @Test
    void tripAcrossTwoConfigurationsForFreeIsFraud() throws Exception {
        int id = newRouteId();
        post(ADMIN, "/api/routes", route(id, "DISTANCE", 5_000, 1_000, 12_000, 1, 2, 3, 4)).expect(200);
        put(ADMIN, "/api/routes/" + id, route(id, "DISTANCE", 5_000, 1_000, 12_000, 1, 2, 3, 5)).expect(200);
        LocalDateTime t = RECENT.plusMinutes(1);

        Card c = activeCard();
        topUp(c, 1, 100_000, 100_000).expect(200);
        assertNull(tx(c, 2, TxType.TAP_IN, 0, 100_000, id, 5, t, 0).expect(200).text("anomaly"));
        String a3 = tx(c, 3, TxType.TAP_OUT, 0, 100_000, id, 4, t.plusMinutes(20), 0).expect(200).text("anomaly");
        assertTrue(has(a3, "FARE_MISMATCH"), "#3 " + a3);
        assertFalse(has(a3, "UNKNOWN_STOP"), "#3 " + a3);
        assertEquals("FRAUD", banSource(c));
        JsonNode trip = trip(c, id);
        assertEquals("COMPLETED", trip.path("status").asText(), "the trip is closed: " + trip);
        assertEquals(4, trip.path("alightStation").asInt());

        // trạm cũ đến trạm mới
        Card d = activeCard();
        topUp(d, 1, 100_000, 100_000).expect(200);
        tx(d, 2, TxType.TAP_IN, 0, 100_000, id, 4, t, 0).expect(200);
        String b3 = tx(d, 3, TxType.TAP_OUT, 0, 100_000, id, 5, t.plusMinutes(20), 0).expect(200).text("anomaly");
        assertTrue(has(b3, "FARE_MISMATCH"), "#3 " + b3);
        assertEquals("FRAUD", banSource(d));

        // dưới mức quẹt xuống rẻ nhất (một trạm: 6.000) cũng là gian lận
        Card e = activeCard();
        topUp(e, 1, 100_000, 100_000).expect(200);
        tx(e, 2, TxType.TAP_IN, 0, 100_000, id, 5, t, 0).expect(200);
        tx(e, 3, TxType.TAP_OUT, 5_999, 94_001, id, 4, t.plusMinutes(20), 0).expect(200);
        assertEquals("FRAUD", banSource(e));
    }

    /** Giá quẹt xuống mà một cấu hình nào đó có thể tính được chấp nhận. */
    @Test
    void tripAcrossTwoConfigurationsAtAPossibleFareIsAccepted() throws Exception {
        int id = newRouteId();
        post(ADMIN, "/api/routes", route(id, "DISTANCE", 5_000, 1_000, 12_000, 1, 2, 3, 4)).expect(200);
        put(ADMIN, "/api/routes/" + id, route(id, "DISTANCE", 5_000, 1_000, 12_000, 1, 2, 3, 5)).expect(200);
        LocalDateTime t = RECENT.plusMinutes(1);
        for (long fare : new long[] {6_000, 8_000}) {
            Card c = activeCard();
            topUp(c, 1, 100_000, 100_000).expect(200);
            tx(c, 2, TxType.TAP_IN, 0, 100_000, id, 5, t, 0).expect(200);
            assertNull(tx(c, 3, TxType.TAP_OUT, fare, 100_000 - fare, id, 4, t.plusMinutes(20), 0).expect(200)
                    .text("anomaly"), "fare " + fare);
            assertNull(blacklistEntry(c.id()));
            assertEquals("COMPLETED", trip(c, id).path("status").asText());
        }
        // giá không cấu hình nào tính ra bị gắn cờ, nhưng cao hơn mức rẻ nhất thì không phải gian lận
        Card d = activeCard();
        topUp(d, 1, 100_000, 100_000).expect(200);
        tx(d, 2, TxType.TAP_IN, 0, 100_000, id, 5, t, 0).expect(200);
        assertEquals("FARE_MISMATCH", tx(d, 3, TxType.TAP_OUT, 6_500, 93_500, id, 4, t.plusMinutes(20), 0)
                .expect(200).text("anomaly"));
        assertNull(blacklistEntry(d.id()));
    }

    /** Tuyến bị xóa rồi tạo lại với các trạm khác. */
    @Test
    void tripAcrossADeletedAndRecreatedRouteForFreeIsFraud() throws Exception {
        int id = newRouteId();
        post(ADMIN, "/api/routes", route(id, "DISTANCE", 5_000, 1_000, 12_000, 1, 2, 3)).expect(200);
        delete(ADMIN, "/api/routes/" + id).expect(204);
        post(ADMIN, "/api/routes", route(id, "DISTANCE", 5_000, 1_000, 12_000, 1, 7, 8)).expect(200);
        LocalDateTime t = RECENT.plusMinutes(1);
        Card c = activeCard();
        topUp(c, 1, 100_000, 100_000).expect(200);
        tx(c, 2, TxType.TAP_IN, 0, 100_000, id, 8, t, 0).expect(200);
        String a3 = tx(c, 3, TxType.TAP_OUT, 0, 100_000, id, 3, t.plusMinutes(20), 0).expect(200).text("anomaly");
        assertTrue(has(a3, "FARE_MISMATCH"), "#3 " + a3);
        assertFalse(has(a3, "UNKNOWN_STOP"), "#3 " + a3);
        assertEquals("FRAUD", banSource(c));
    }

    // ------------------------------------------------------------------ N3: loại chuyến đi khi đổi cách tính tiền

    /** Đồng hạng 7.000 đổi sang theo chặng hai giờ trước; một máy ngoại tuyến vẫn bán chuyến đồng hạng. */
    @Test
    void flatRideOnACachedTableBeforeAGapIsNotFraud() throws Exception {
        int id = newRouteId();
        routeChangedAt(now().minusDays(3), now().minusHours(2), route(id, "FLAT", 7_000, 0, 7_000, 1, 2, 3),
                route(id, "DISTANCE", 5_000, 1_000, 9_000, 1, 2, 3));
        LocalDateTime t = RECENT.plusMinutes(1);
        Card c = activeCard();
        topUp(c, 1, 100_000, 100_000).expect(200);
        assertNull(tx(c, 2, TxType.TAP_IN, 7_000, 93_000, id, 1, t, 0).expect(200).text("anomaly"));
        authorizeTopUp(c, 50_000, t.plusMinutes(10));
        // #3 là lần nạp đã ký, chưa gửi lên
        assertEquals("COUNTER_GAP", tx(c, 4, TxType.TAP_IN, 7_000, 136_000, 1, 101, t.plusMinutes(30), 0)
                .expect(200).text("anomaly"));
        assertNull(blacklistEntry(c.id()));
        assertNull(tx(c, 3, TxType.TOP_UP, 50_000, 143_000, 0, 0, t.plusMinutes(10), 0).expect(200).text("anomaly"));
        assertNull(anomaly(c, 4));
        assertNull(blacklistEntry(c.id()));
        JsonNode trip = trip(c, id);
        assertEquals("COMPLETED", trip.path("status").asText(), "flat ride: " + trip);
        assertEquals(7_000, trip.path("fare").asLong());
    }

    /** Không có khoảng trống: chuyến đồng hạng hoàn tất, không phải chuyến theo chặng chưa đóng. */
    @Test
    void flatRideOnACachedTableIsACompletedTrip() throws Exception {
        int id = newRouteId();
        routeChangedAt(now().minusDays(3), now().minusHours(2), route(id, "FLAT", 7_000, 0, 7_000, 1, 2, 3),
                route(id, "DISTANCE", 5_000, 1_000, 9_000, 1, 2, 3));
        LocalDateTime t = RECENT.plusMinutes(1);
        Card c = activeCard();
        topUp(c, 1, 100_000, 100_000).expect(200);
        assertNull(tx(c, 2, TxType.TAP_IN, 7_000, 93_000, id, 1, t, 0).expect(200).text("anomaly"));
        assertNull(tx(c, 3, TxType.TAP_IN, 7_000, 86_000, 1, 101, t.plusMinutes(30), 0).expect(200).text("anomaly"));
        assertNull(blacklistEntry(c.id()));
        assertEquals("COMPLETED", trip(c, id).path("status").asText());

        // máy biết thay đổi mở chuyến theo chặng với 0 và đóng nó bằng giá theo chặng
        Card d = activeCard();
        topUp(d, 1, 100_000, 100_000).expect(200);
        assertNull(tx(d, 2, TxType.TAP_IN, 0, 100_000, id, 1, t, 0).expect(200).text("anomaly"));
        assertEquals("OPEN", trip(d, id).path("status").asText());
        assertNull(tx(d, 3, TxType.TAP_OUT, 7_000, 93_000, id, 3, t.plusMinutes(10), 0).expect(200).text("anomaly"));
        JsonNode trip = trip(d, id);
        assertEquals("COMPLETED", trip.path("status").asText());
        assertEquals(2, trip.path("stops").asInt());
        assertNull(blacklistEntry(d.id()));
    }

    /** Theo chặng đổi sang đồng hạng hai giờ trước; thẻ quên quẹt xuống khỏi chuyến theo chặng ở bảng cũ. */
    @Test
    void forgottenTapOutOnTheOldDistanceTableIsPenalisedOnThatRoute() throws Exception {
        int id = newRouteId();
        routeChangedAt(now().minusDays(3), now().minusHours(2), route(id, "DISTANCE", 5_000, 1_000, 9_000, 1, 2, 3),
                route(id, "FLAT", 7_000, 0, 7_000, 1, 2, 3));
        LocalDateTime t = RECENT.plusMinutes(1);
        Card c = activeCard();
        topUp(c, 1, 100_000, 100_000).expect(200);
        assertNull(tx(c, 2, TxType.TAP_IN, 0, 100_000, id, 1, t, 0).expect(200).text("anomaly"));
        String a3 = tx(c, 3, TxType.TAP_IN, 7_000 + 9_000, 84_000, 1, 101, t.plusMinutes(30), PENALTY).expect(200)
                .text("anomaly");
        assertNull(a3, "#3 " + a3);
        assertNull(blacklistEntry(c.id()));
        JsonNode forgotten = trip(c, id);
        assertEquals("UNCLOSED", forgotten.path("status").asText());
        assertEquals(9_000, forgotten.path("penalty").asLong());
        assertEquals(7_000, trip(c, 1).path("fare").asLong());
        String day = t.toLocalDate().toString();
        JsonNode rev = get(ADMIN, "/api/reports/revenue?from=" + day + "&to=" + day + "&routeId=" + id).expect(200)
                .body();
        assertEquals(1, rev.size(), rev.toString());
        assertEquals(9_000, rev.get(0).path("penaltyRevenue").asLong());
        assertEquals(0, rev.get(0).path("fareRevenue").asLong());
    }

    // ------------------------------------------------------------------ N5: mã của tuyến đã xóa

    @Test
    void reportsShowTheCodeInForceAtTheRide() throws Exception {
        int id = newRouteId();
        LocalDateTime created = now().minusHours(5);
        callWithToken(adminAt(created), HttpMethod.POST, "/api/routes",
                route(id, "OLD" + id, "FLAT", 7_000, 0, 7_000, 1, 2)).expect(200);
        callWithToken(adminAt(created.plusHours(1)), HttpMethod.DELETE, "/api/routes/" + id, null).expect(204);
        clock.reset();
        // chuyến đi bán ngoại tuyến trước khi xóa đến nơi sau đó
        LocalDateTime ride = created.plusMinutes(30);
        Card c = activeCard();
        authorizeTopUp(c, 100_000, ride.minusMinutes(5));
        tx(c, 1, TxType.TOP_UP, 100_000, 100_000, 0, 0, ride.minusMinutes(5), 0).expect(200);
        assertNull(tx(c, 2, TxType.TAP_IN, 7_000, 93_000, id, 1, ride, 0).expect(200).text("anomaly"));

        String day = ride.toLocalDate().toString();
        assertEquals("OLD" + id, trip(c, id).path("routeCode").asText(null));
        assertCodes(day, id, "OLD" + id);

        // id tuyến được dùng lại cho tuyến khác: dữ liệu cũ giữ mã của nó
        LocalDateTime recreated = now().minusMinutes(30);
        callWithToken(adminAt(recreated), HttpMethod.POST, "/api/routes",
                route(id, "NEW" + id, "FLAT", 9_000, 0, 9_000, 1, 2)).expect(200);
        clock.reset();
        assertEquals("OLD" + id, trip(c, id).path("routeCode").asText(null));
        Card d = activeCard();
        topUp(d, 1, 100_000, 100_000).expect(200);
        LocalDateTime later = now().minusMinutes(10);
        assertNull(tx(d, 2, TxType.TAP_IN, 9_000, 91_000, id, 1, later, 0).expect(200).text("anomaly"));
        assertEquals("NEW" + id, trip(d, id).path("routeCode").asText(null));
        if (later.toLocalDate().equals(ride.toLocalDate())) {
            // cả hai trong một ngày: mỗi mã một dòng
            assertRows(get(ADMIN, "/api/reports/ridership?from=" + day + "&to=" + day + "&routeId=" + id).expect(200)
                    .body(), "rides", Map.of("OLD" + id, 1L, "NEW" + id, 1L));
            assertRows(get(ADMIN, "/api/reports/revenue?from=" + day + "&to=" + day + "&routeId=" + id).expect(200)
                    .body(), "fareRevenue", Map.of("OLD" + id, 7_000L, "NEW" + id, 9_000L));
        } else {
            assertCodes(day, id, "OLD" + id);
        }
    }

    private void assertCodes(String day, int id, String code) throws Exception {
        JsonNode rides = get(ADMIN, "/api/reports/ridership?from=" + day + "&to=" + day + "&routeId=" + id)
                .expect(200).body();
        assertEquals(1, rides.size(), rides.toString());
        assertEquals(code, rides.get(0).path("routeCode").asText(null), rides.toString());
        JsonNode rev = get(ADMIN, "/api/reports/revenue?from=" + day + "&to=" + day + "&routeId=" + id)
                .expect(200).body();
        assertEquals(1, rev.size(), rev.toString());
        assertEquals(code, rev.get(0).path("routeCode").asText(null), rev.toString());
    }

    private static void assertRows(JsonNode rows, String field, Map<String, Long> byCode) {
        Map<String, Long> actual = new HashMap<>();
        rows.forEach(r -> actual.merge(r.path("routeCode").asText(null), r.path(field).asLong(), Long::sum));
        assertEquals(byCode, actual, rows.toString());
    }
}
