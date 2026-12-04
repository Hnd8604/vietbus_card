package com.buscard.backend;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.buscard.backend.spec.MutableClock;
import com.buscard.backend.spec.SpecClockConfig;
import com.buscard.common.CardConstants;
import com.buscard.common.CardConstants.TxType;
import com.fasterxml.jackson.databind.JsonNode;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpMethod;

/**
 * Tái hiện các lỗi của vòng kiểm định thứ tư (Q6), mỗi test viết trước khi sửa: bản ghi tại trạm hoặc tuyến mà
 * backend không biết (M1), và thẻ trung thực bị xét theo bảng giá đã đổi sau chuyến đi (M2).
 */
@Import(SpecClockConfig.class)
class FourthRoundApiTest extends ApiTestSupport {

    private static final int PENALTY = CardConstants.FLAG_PENALTY;

    @Autowired
    private MutableClock clock;

    @AfterEach
    void resetClock() {
        clock.reset();
    }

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

    private static Map<String, Object> route(int id, String mode, long base, long perStation, long max,
                                             int... stations) {
        Map<String, Object> m = new HashMap<>(Map.of("routeId", id, "code", "Q" + id, "name", "Tuyến Q6 " + id,
                "mode", mode, "baseFare", base, "farePerStation", perStation, "maxFare", max,
                "monthlyPassPrice", 100_000));
        List<Map<String, Object>> list = new ArrayList<>();
        for (int i = 0; i < stations.length; i++) {
            list.add(Map.of("stationId", stations[i], "sequenceOrder", i + 1, "name", "Trạm " + stations[i]));
        }
        m.put("stations", list);
        return m;
    }

    private int newRoute(String mode, long base, long perStation, long max, int... stations) throws Exception {
        int id = newRouteId();
        post(ADMIN, "/api/routes", route(id, mode, base, perStation, max, stations)).expect(200);
        return id;
    }

    // ------------------------------------------------------------------ M1: trạm và tuyến không xác định

    /** A1: lần quẹt xuống tại trạm tuyến chưa từng có sẽ đóng chuyến miễn phí nếu không bị bắt. */
    @Test
    void tapOutAtAnUnknownStopIsFraud() throws Exception {
        Card c = activeCard();
        topUp(c, 1, 100_000, 100_000).expect(200);                                             // #1
        LocalDateTime t = RECENT.plusMinutes(1);
        tx(c, 2, TxType.TAP_IN, 0, 100_000, 86, 8601, t, 0).expect(200);                       // #2 thật
        String a3 = tx(c, 3, TxType.TAP_OUT, 0, 100_000, 86, 9999, t.plusMinutes(10), 0).expect(200)
                .text("anomaly");                                                              // #3 không có trạm này
        tx(c, 4, TxType.TAP_IN, 7_000, 93_000, 1, 101, t.plusMinutes(20), 0).expect(200);      // #4
        assertTrue(has(a3, "UNKNOWN_STOP"), "#3 " + a3);
        assertEquals("FRAUD", banSource(c));
        // trạm không xác định không đóng chuyến theo chặng như một chuyến miễn phí đã hoàn tất
        JsonNode trip86 = trip(c, 86);
        assertTrue(!"COMPLETED".equals(trip86.path("status").asText()), "trip 86: " + trip86);
        assertTrue(audit("FRAUD_DETECTED", c.id()) != null);
    }

    /** A2: lần quẹt lên trên tuyến không tồn tại, với "tiền phạt" bằng 0 cho chuyến theo chặng đang mở. */
    @Test
    void tapInOnAnUnknownRouteIsFraudAndItsPenaltyIsChecked() throws Exception {
        Card c = activeCard();
        topUp(c, 1, 100_000, 100_000).expect(200);
        LocalDateTime t = RECENT.plusMinutes(1);
        tx(c, 2, TxType.TAP_IN, 0, 100_000, 86, 8601, t, 0).expect(200);
        String a3 = tx(c, 3, TxType.TAP_IN, 0, 100_000, 999, 9901, t.plusMinutes(10), PENALTY).expect(200)
                .text("anomaly");
        assertTrue(has(a3, "UNKNOWN_STOP"), "#3 " + a3);
        assertTrue(has(a3, "FARE_MISMATCH"), "penalty 0 for an open trip on 86: " + a3);
        assertEquals("FRAUD", banSource(c));
    }

    /** A3: lần quẹt lên tại trạm tuyến không có, rồi quẹt xuống miễn phí. */
    @Test
    void boardingAtAnUnknownStopIsFraud() throws Exception {
        Card c = activeCard();
        topUp(c, 1, 100_000, 100_000).expect(200);
        LocalDateTime t = RECENT.plusMinutes(1);
        String a2 = tx(c, 2, TxType.TAP_IN, 0, 100_000, 86, 9999, t, 0).expect(200).text("anomaly");
        String a3 = tx(c, 3, TxType.TAP_OUT, 0, 100_000, 86, 8607, t.plusMinutes(10), 0).expect(200)
                .text("anomaly");
        assertTrue(has(a2, "UNKNOWN_STOP"), "#2 " + a2);
        assertTrue(has(a3, "UNKNOWN_STOP"), "#3 boarded at an unknown stop: " + a3);
        assertEquals("FRAUD", banSource(c));
    }

    /** Trạm của tuyến khác không phải trạm của tuyến này. */
    @Test
    void stopOfAnotherRouteIsUnknown() throws Exception {
        Card c = activeCard();
        topUp(c, 1, 100_000, 100_000).expect(200);
        String a2 = tx(c, 2, TxType.TAP_IN, 7_000, 93_000, 1, 3201, RECENT.plusMinutes(1), 0).expect(200)
                .text("anomaly");
        assertTrue(has(a2, "UNKNOWN_STOP"), "#2 " + a2);
        assertEquals("FRAUD", banSource(c));
    }

    /** Trạm chỉ có trong một cấu hình đã ngừng hơn 30 ngày trước chuyến đi là không xác định. */
    @Test
    void stopRetiredMoreThanThirtyDaysBeforeTheRideIsUnknown() throws Exception {
        clock.freezeAt(LocalDateTime.now().minusDays(40));
        String admin = login(ADMIN, ADMIN + "123").expect(200).text("token");
        int id = newRouteId();
        callWithToken(admin, HttpMethod.POST, "/api/routes", route(id, "FLAT", 6_000, 0, 6_000, 1, 2, 3)).expect(200);
        callWithToken(admin, HttpMethod.PUT, "/api/routes/" + id, route(id, "FLAT", 6_000, 0, 6_000, 1, 2))
                .expect(200);
        clock.reset();

        Card c = activeCard();
        topUp(c, 1, 100_000, 100_000).expect(200);
        String a2 = tx(c, 2, TxType.TAP_IN, 6_000, 94_000, id, 3, RECENT.plusMinutes(1), 0).expect(200)
                .text("anomaly");
        assertTrue(has(a2, "UNKNOWN_STOP"), "#2 " + a2);
        assertEquals("FRAUD", banSource(c));

        Card d = activeCard();
        topUp(d, 1, 100_000, 100_000).expect(200);
        assertNull(tx(d, 2, TxType.TAP_IN, 6_000, 94_000, id, 2, RECENT.plusMinutes(1), 0).expect(200)
                .text("anomaly"));
        assertNull(blacklistEntry(d.id()));
    }

    // ------------------------------------------------------------------ M2: thay đổi giá vé

    /** D1: máy vẫn tính giá đồng hạng cũ sau khi admin tăng giá. */
    @Test
    void priceRaiseDoesNotFlagAnHonestCard() throws Exception {
        int id = newRoute("FLAT", 7_000, 0, 7_000, 1, 2);
        Card c = activeCard();
        topUp(c, 1, 100_000, 100_000).expect(200);
        LocalDateTime t = RECENT.plusMinutes(1);
        tx(c, 2, TxType.TAP_IN, 7_000, 93_000, id, 1, t, 0).expect(200);
        put(ADMIN, "/api/routes/" + id, route(id, "FLAT", 8_000, 0, 8_000, 1, 2)).expect(200);
        assertNull(tx(c, 3, TxType.TAP_IN, 7_000, 86_000, id, 1, t.plusMinutes(5), 0).expect(200).text("anomaly"));
        // máy đã có giá mới cũng đúng
        assertNull(tx(c, 4, TxType.TAP_IN, 8_000, 78_000, id, 2, t.plusMinutes(6), 0).expect(200).text("anomaly"));
        assertNull(blacklistEntry(c.id()));
        // API vẫn chỉ hiển thị cấu hình hiện tại
        assertEquals(8_000, get(TERMINAL, "/api/fares/quote?routeId=" + id).expect(200).num("fare"));

        // thấp hơn mọi giá vé đang hiệu lực vẫn là gian lận
        Card d = activeCard();
        topUp(d, 1, 100_000, 100_000).expect(200);
        String a2 = tx(d, 2, TxType.TAP_IN, 6_000, 94_000, id, 1, t.plusMinutes(7), 0).expect(200).text("anomaly");
        assertTrue(has(a2, "FARE_MISMATCH"), "#2 " + a2);
        assertEquals("FRAUD", banSource(d));
    }

    /** Giảm giá: bản ghi tính theo giá cũ cao hơn đến sau khi đổi. */
    @Test
    void priceCutThenLateRecordAtTheOldFareIsNotFlagged() throws Exception {
        int id = newRoute("FLAT", 8_000, 0, 8_000, 1, 2);
        Card c = activeCard();
        topUp(c, 1, 100_000, 100_000).expect(200);
        LocalDateTime t = RECENT.plusMinutes(1);
        // #2 quẹt ngoại tuyến với 8.000 trước khi giảm
        put(ADMIN, "/api/routes/" + id, route(id, "FLAT", 7_000, 0, 7_000, 1, 2)).expect(200);
        assertNull(tx(c, 2, TxType.TAP_IN, 8_000, 92_000, id, 1, t, 0).expect(200).text("anomaly"));
        assertNull(blacklistEntry(c.id()));
    }

    /** Trạm mới thêm vào tuyến có thể quẹt được, và giá theo chặng tính cả nó. */
    @Test
    void newStationCanBeUsed() throws Exception {
        int id = newRoute("DISTANCE", 5_000, 1_000, 12_000, 1, 2);
        put(ADMIN, "/api/routes/" + id, route(id, "DISTANCE", 5_000, 1_000, 12_000, 1, 2, 3)).expect(200);
        Card c = activeCard();
        topUp(c, 1, 100_000, 100_000).expect(200);
        LocalDateTime t = RECENT.plusMinutes(1);
        assertNull(tx(c, 2, TxType.TAP_IN, 0, 100_000, id, 1, t, 0).expect(200).text("anomaly"));
        assertNull(tx(c, 3, TxType.TAP_OUT, 7_000, 93_000, id, 3, t.plusMinutes(10), 0).expect(200).text("anomaly"));
        assertNull(blacklistEntry(c.id()));
    }

    /** Tuyến bị xóa trước khi có ai dùng, trong khi một máy ngoại tuyến vẫn tiếp tục bán chuyến trên đó. */
    @Test
    void deletedRouteStillPricesOfflineRidesInTheWindow() throws Exception {
        int id = newRoute("DISTANCE", 4_000, 1_000, 9_000, 1, 2, 3);
        delete(ADMIN, "/api/routes/" + id).expect(204);
        delete(ADMIN, "/api/routes/" + id).expect(404);
        for (JsonNode r : get(TERMINAL, "/api/routes").expect(200).body()) {
            assertTrue(r.path("routeId").asInt() != id, "deleted route listed");
        }
        Card c = activeCard();
        topUp(c, 1, 100_000, 100_000).expect(200);
        LocalDateTime t = RECENT.plusMinutes(1);
        assertNull(tx(c, 2, TxType.TAP_IN, 0, 100_000, id, 1, t, 0).expect(200).text("anomaly"));
        assertNull(tx(c, 3, TxType.TAP_OUT, 6_000, 94_000, id, 3, t.plusMinutes(10), 0).expect(200).text("anomaly"));
        assertNull(blacklistEntry(c.id()));
        JsonNode trip = trip(c, id);
        assertEquals("COMPLETED", trip.path("status").asText());
        assertEquals(6_000, trip.path("fare").asLong());
    }

    /** Quy tắc khoảng trống Q5: lần quẹt xuống rẻ nhất được xét theo giá vé có hiệu lực quanh chuyến đi, không phải hôm nay. */
    @Test
    void gapRuleUsesTheFareInForceAtTheRide() throws Exception {
        int id = newRoute("DISTANCE", 5_000, 1_000, 12_000, 1, 2, 3);
        Card c = activeCard();
        topUp(c, 1, 100_000, 100_000).expect(200);
        LocalDateTime t = RECENT.plusMinutes(1);
        tx(c, 2, TxType.TAP_IN, 0, 100_000, id, 1, t, 0).expect(200);
        put(ADMIN, "/api/routes/" + id, route(id, "DISTANCE", 6_000, 1_000, 12_000, 1, 2, 3)).expect(200);
        // #3 quẹt xuống 1 -> 1 với giá cơ bản cũ 5.000, chưa gửi lên
        assertEquals("COUNTER_GAP", tx(c, 4, TxType.TAP_IN, 7_000, 88_000, 1, 101, t.plusMinutes(5), 0)
                .expect(200).text("anomaly"));
        assertNull(blacklistEntry(c.id()));
        assertNull(tx(c, 3, TxType.TAP_OUT, 5_000, 95_000, id, 1, t.plusMinutes(3), 0).expect(200).text("anomaly"));
        assertNull(anomaly(c, 4));
        assertNull(blacklistEntry(c.id()));
    }

    /** Tiền phạt quên quẹt xuống theo giá tối đa có hiệu lực khi máy tính tiền. */
    @Test
    void penaltyAtTheOldMaximumFareIsNotFlagged() throws Exception {
        int id = newRoute("DISTANCE", 5_000, 1_000, 12_000, 1, 2, 3);
        Card c = activeCard();
        topUp(c, 1, 100_000, 100_000).expect(200);
        LocalDateTime t = RECENT.plusMinutes(1);
        tx(c, 2, TxType.TAP_IN, 0, 100_000, id, 1, t, 0).expect(200);
        put(ADMIN, "/api/routes/" + id, route(id, "DISTANCE", 5_000, 1_000, 15_000, 1, 2, 3)).expect(200);
        assertNull(tx(c, 3, TxType.TAP_IN, 19_000, 81_000, 1, 101, t.plusMinutes(5), PENALTY).expect(200)
                .text("anomaly"));
        assertNull(blacklistEntry(c.id()));
        // tiền phạt dưới mọi giá tối đa đang hiệu lực vẫn là gian lận
        Card d = activeCard();
        topUp(d, 1, 100_000, 100_000).expect(200);
        tx(d, 2, TxType.TAP_IN, 0, 100_000, id, 1, t, 0).expect(200);
        assertTrue(has(tx(d, 3, TxType.TAP_IN, 10_000, 90_000, 1, 101, t.plusMinutes(5), PENALTY).expect(200)
                .text("anomaly"), "FARE_MISMATCH"));
        assertEquals("FRAUD", banSource(d));
    }
}
