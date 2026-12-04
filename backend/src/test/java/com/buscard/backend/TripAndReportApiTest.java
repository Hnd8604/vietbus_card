package com.buscard.backend;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.buscard.common.CardConstants;
import com.buscard.common.CardConstants.Category;
import com.buscard.common.CardConstants.TxType;
import com.fasterxml.jackson.databind.JsonNode;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.stream.StreamSupport;
import org.junit.jupiter.api.Test;

class TripAndReportApiTest extends ApiTestSupport {

    private static final int PASS = CardConstants.FLAG_PASS_USED;
    private static final int PENALTY = CardConstants.FLAG_PENALTY;

    /** Cũ nhất trước. */
    private List<JsonNode> trips(Card c) throws Exception {
        return StreamSupport.stream(get(ADMIN, "/api/trips?cardId=" + c.id()).expect(200).at("items").spliterator(), false)
                .sorted((a, b) -> a.path("boardTime").asText().compareTo(b.path("boardTime").asText())).toList();
    }

    private static void assertTrip(JsonNode t, String status, long fare, long penalty, boolean pass) {
        assertEquals(status, t.path("status").asText(), t.toString());
        assertEquals(fare, t.path("fare").asLong(), t.toString());
        assertEquals(penalty, t.path("penalty").asLong(), t.toString());
        assertEquals(pass, t.path("passUsed").asBoolean(), t.toString());
    }

    private static LocalDateTime at(int day, int hour) {
        return LocalDateTime.of(2026, 3, day, hour, 0);
    }

    @Test
    void flatTripIsCompletedOnBoarding() throws Exception {
        Card c = activeCard();
        topUp(c, 1, 50_000, 50_000).expect(200);
        tx(c, 2, TxType.TAP_IN, 7_000, 43_000, 1, 103, at(1, 8), 0).expect(200);
        JsonNode t = trips(c).get(0);
        assertTrip(t, "COMPLETED", 7_000, 0, false);
        assertEquals("01", t.path("routeCode").asText());
        assertEquals("Bờ Hồ", t.path("boardStationName").asText());
        assertEquals("2026-03-01T08:00:00", t.path("boardTime").asText());
        assertTrue(t.path("alightStation").isNull());
        assertTrue(t.path("stops").isNull());
    }

    @Test
    void distanceTripOpensThenCompletes() throws Exception {
        Card c = activeCard();
        topUp(c, 1, 50_000, 50_000).expect(200);
        tx(c, 2, TxType.TAP_IN, 0, 50_000, 86, 8601, at(2, 8), 0).expect(200);
        JsonNode open = trips(c).get(0);
        assertTrip(open, "OPEN", 0, 0, false);
        tx(c, 3, TxType.TAP_OUT, 10_000, 40_000, 86, 8603, at(2, 9), 0).expect(200);
        JsonNode done = trips(c).get(0);
        assertTrip(done, "COMPLETED", 10_000, 0, false);
        assertEquals(open.path("id").asLong(), done.path("id").asLong(), "trip id is stable");
        assertEquals(2, done.path("stops").asInt());
        assertEquals("Long Biên", done.path("alightStationName").asText());
        assertEquals("2026-03-02T09:00:00", done.path("alightTime").asText());
        assertEquals(1, trips(c).size());
    }

    @Test
    void penaltyBelongsToTheForgottenTripAndTheFlatFareToTheNewOne() throws Exception {
        Card c = activeCard();
        topUp(c, 1, 100_000, 100_000).expect(200);
        tx(c, 2, TxType.TAP_IN, 0, 100_000, 86, 8601, at(3, 8), 0).expect(200);
        // tiền phạt 20.000 (giá tối đa tuyến 86) + giá đồng hạng 7.000 của tuyến 1
        tx(c, 3, TxType.TAP_IN, 27_000, 73_000, 1, 101, at(3, 10), PENALTY).expect(200);
        List<JsonNode> t = trips(c);
        assertTrip(t.get(0), "UNCLOSED", 0, 20_000, false);
        assertTrip(t.get(1), "COMPLETED", 7_000, 0, false);
    }

    @Test
    void penaltyUsesTheCategoryDiscount() throws Exception {
        Card c = activeCard(Category.STUDENT);
        topUp(c, 1, 100_000, 100_000).expect(200);
        tx(c, 2, TxType.TAP_IN, 0, 100_000, 86, 8601, at(3, 8), 0).expect(200);
        tx(c, 3, TxType.TAP_IN, 13_500, 86_500, 1, 101, at(3, 10), PENALTY).expect(200);
        assertTrip(trips(c).get(0), "UNCLOSED", 0, 10_000, false);
        assertTrip(trips(c).get(1), "COMPLETED", 3_500, 0, false);
    }

    @Test
    void forgottenDistanceTripFollowedByAnotherDistanceTrip() throws Exception {
        Card c = activeCard();
        topUp(c, 1, 100_000, 100_000).expect(200);
        tx(c, 2, TxType.TAP_IN, 0, 100_000, 86, 8601, at(3, 8), 0).expect(200);
        tx(c, 3, TxType.TAP_IN, 20_000, 80_000, 86, 8602, at(3, 10), PENALTY).expect(200);
        tx(c, 4, TxType.TAP_OUT, 7_500, 72_500, 86, 8603, at(3, 11), 0).expect(200);
        assertTrip(trips(c).get(0), "UNCLOSED", 0, 20_000, false);
        assertTrip(trips(c).get(1), "COMPLETED", 7_500, 0, false);
    }

    @Test
    void passRidesAreRecognised() throws Exception {
        Card c = activeCard();
        topUp(c, 1, 500_000, 500_000).expect(200);
        // vé tháng một tuyến trên 86
        signPass(KIOSK, c, 1, 86, at(4, 7).toLocalDate().plusDays(30), 250_000, at(4, 7), null).expect(200);
        tx(c, 2, TxType.BUY_PASS, 250_000, 250_000, 86, 0, at(4, 7), 1).expect(200);
        tx(c, 3, TxType.TAP_IN, 0, 250_000, 86, 8601, at(4, 8), PASS).expect(200);
        assertTrip(trips(c).get(0), "OPEN", 0, 0, true);
        // quên quẹt, nhưng được vé tháng bao phủ => không phạt; chuyến mới trên tuyến 1 không được bao phủ nên phải trả
        tx(c, 4, TxType.TAP_IN, 7_000, 243_000, 1, 101, at(4, 10), 0).expect(200);
        List<JsonNode> t = trips(c);
        assertTrip(t.get(0), "UNCLOSED", 0, 0, true);
        assertTrip(t.get(1), "COMPLETED", 7_000, 0, false);
        // lại cùng tuyến, đóng bằng vé tháng
        tx(c, 5, TxType.TAP_IN, 0, 243_000, 86, 8601, at(4, 12), PASS).expect(200);
        tx(c, 6, TxType.TAP_OUT, 0, 243_000, 86, 8607, at(4, 13), PASS).expect(200);
        assertTrip(trips(c).get(2), "COMPLETED", 0, 0, true);
    }

    /** Trước S5 thẻ cũng đặt PASS_USED khi vé tháng chỉ bao phủ chuyến quên quẹt trước đó. */
    @Test
    void recordFromAnOlderAppletDoesNotMakeAPaidRideAPassRide() throws Exception {
        Card c = activeCard();
        topUp(c, 1, 500_000, 500_000).expect(200);
        signPass(KIOSK, c, 1, 86, at(4, 7).toLocalDate().plusDays(30), 250_000, at(4, 7), null).expect(200);
        tx(c, 2, TxType.BUY_PASS, 250_000, 250_000, 86, 0, at(4, 7), 1).expect(200);
        tx(c, 3, TxType.TAP_IN, 0, 250_000, 86, 8601, at(4, 8), PASS).expect(200);
        tx(c, 4, TxType.TAP_IN, 7_000, 243_000, 1, 101, at(4, 10), PASS).expect(200);
        assertTrip(trips(c).get(0), "UNCLOSED", 0, 0, true);
        assertTrip(trips(c).get(1), "COMPLETED", 7_000, 0, false);
    }

    @Test
    void passFlagOnARideIsTakenAsIs() throws Exception {
        Card c = activeCard(Category.ELDERLY);
        // vé liên tuyến mua miễn phí không được công nhận, nhưng thẻ nói chuyến đi đã dùng vé tháng: tin theo thẻ
        tx(c, 1, TxType.TAP_IN, 0, 0, 1, 101, at(4, 8), PASS).expect(200);
        tx(c, 2, TxType.TAP_IN, 0, 0, 32, 3201, at(4, 9), 0).expect(200);
        assertTrip(trips(c).get(0), "COMPLETED", 0, 0, true);
        assertTrip(trips(c).get(1), "COMPLETED", 0, 0, false);
    }

    @Test
    void lateTapOutTurnsAnUnclosedTripIntoACompletedOne() throws Exception {
        Card c = activeCard();
        topUp(c, 1, 100_000, 100_000).expect(200);
        tx(c, 2, TxType.TAP_IN, 0, 100_000, 86, 8601, at(5, 8), 0).expect(200);
        tx(c, 4, TxType.TAP_IN, 7_000, 83_000, 1, 101, at(5, 12), 0).expect(200);
        assertEquals("UNCLOSED", trips(c).get(0).path("status").asText());
        tx(c, 3, TxType.TAP_OUT, 10_000, 90_000, 86, 8603, at(5, 9), 0).expect(200);
        assertTrip(trips(c).get(0), "COMPLETED", 10_000, 0, false);
        assertTrip(trips(c).get(1), "COMPLETED", 7_000, 0, false);
        assertEquals(2, trips(c).size());
    }

    @Test
    void penaltyIsReassignedWhenTheForgottenTripArrivesLate() throws Exception {
        Card c = activeCard();
        topUp(c, 1, 100_000, 100_000).expect(200);
        tx(c, 3, TxType.TAP_IN, 27_000, 73_000, 1, 101, at(6, 10), PENALTY).expect(200);
        assertTrip(trips(c).get(0), "COMPLETED", 7_000, 0, false);
        tx(c, 2, TxType.TAP_IN, 0, 100_000, 86, 8601, at(6, 8), 0).expect(200);
        assertTrip(trips(c).get(0), "UNCLOSED", 0, 20_000, false);
        assertTrip(trips(c).get(1), "COMPLETED", 7_000, 0, false);
    }

    @Test
    void tapOutWithoutTapInCreatesNoTrip() throws Exception {
        Card c = activeCard();
        topUp(c, 1, 100_000, 100_000).expect(200);
        tx(c, 2, TxType.TAP_OUT, 10_000, 90_000, 86, 8603, at(6, 8), 0).expect(200);
        assertEquals(0, trips(c).size());
    }

    @Test
    void tripFiltersAndKioskRestriction() throws Exception {
        Card c = activeCard();
        topUp(c, 1, 100_000, 100_000).expect(200);
        tx(c, 2, TxType.TAP_IN, 7_000, 93_000, 1, 101, at(7, 23), 0).expect(200);
        tx(c, 3, TxType.TAP_IN, 8_000, 85_000, 32, 3201, at(8, 0), 0).expect(200);
        String q = "/api/trips?cardId=" + c.id();
        assertEquals(2, get(ADMIN, q).expect(200).num("total"));
        assertEquals(1, get(ADMIN, q + "&routeId=32").num("total"));
        assertEquals(1, get(ADMIN, q + "&to=2026-03-07").num("total"));
        assertEquals(1, get(ADMIN, q + "&from=2026-03-08").num("total"));
        get(KIOSK, q).expect(403); // Q2: chỉ khi có phiên chủ thẻ của thẻ đó
        asHolderOf(c, 3);
        assertEquals(2, get(KIOSK, q + "&from=2026-03-07&to=2026-03-08").num("total"));
        get(KIOSK, "/api/trips").expect(403);
        get(TERMINAL, q).expect(403);
        assertTrue(get(ADMIN, "/api/trips?size=1").expect(200).num("total") >= 2);
    }

    // ------------------------------------------------------------------ báo cáo

    private int newRoute(String mode, long base, long perStation, long max) throws Exception {
        int id = newRouteId();
        post(ADMIN, "/api/routes", Map.of("routeId", id, "code", "T" + id, "name", "Tuyến thử", "mode", mode,
                "baseFare", base, "farePerStation", perStation, "maxFare", max, "monthlyPassPrice", 100_000,
                "stations", List.of(Map.of("stationId", 1, "sequenceOrder", 1, "name", "A"),
                        Map.of("stationId", 2, "sequenceOrder", 2, "name", "B")))).expect(200);
        return id;
    }

    @Test
    void ridershipRevenueAndSummaryAddUp() throws Exception {
        int flat = newRoute("FLAT", 6_000, 0, 6_000);
        int distance = newRoute("DISTANCE", 4_000, 1_000, 15_000);
        LocalDateTime d1 = LocalDateTime.of(2025, 7, 1, 8, 0);
        LocalDateTime d2 = LocalDateTime.of(2025, 7, 2, 23, 59);
        String range = "from=2025-07-01&to=2025-07-02";

        Card a = activeCard();
        authorizeTopUp(a, 1_000_000, d1);
        tx(a, 1, TxType.TOP_UP, 1_000_000, 1_000_000, 0, 0, d1, 0).expect(200);
        tx(a, 2, TxType.TAP_IN, 6_000, 994_000, flat, 1, d1, 0).expect(200);
        tx(a, 3, TxType.TAP_IN, 0, 994_000, distance, 1, d1.plusHours(1), 0).expect(200);
        tx(a, 4, TxType.TAP_OUT, 5_000, 989_000, distance, 2, d1.plusHours(2), 0).expect(200);
        tx(a, 5, TxType.TAP_IN, 0, 989_000, distance, 1, d1.plusHours(3), 0).expect(200);
        tx(a, 6, TxType.TAP_IN, 21_000, 968_000, flat, 1, d2, PENALTY).expect(200); // 15.000 + 6.000
        signPass(KIOSK, a, 1, flat, d2.toLocalDate().plusDays(30), 100_000, d2, null).expect(200);
        signPass(KIOSK, a, 2, 0, d2.toLocalDate().plusDays(30), 280_000, d2, null).expect(200);
        tx(a, 7, TxType.BUY_PASS, 100_000, 868_000, flat, 0, d2, 1).expect(200);
        tx(a, 8, TxType.BUY_PASS, 280_000, 588_000, 0, 0, d2, 2).expect(200);
        tx(a, 9, TxType.TAP_IN, 0, 588_000, flat, 1, d2, PASS).expect(200);
        // ngoài khoảng
        tx(a, 10, TxType.TAP_IN, 0, 588_000, flat, 1, d2.plusMinutes(1), PASS).expect(200);

        JsonNode rides = get(ADMIN, "/api/reports/ridership?" + range).expect(200).body();
        assertEquals(3, rides.size(), rides.toString());
        assertRow(rides.get(0), "2025-07-01", flat, "rides", 1, "passRides", 0);
        assertRow(rides.get(1), "2025-07-01", distance, "rides", 2, "passRides", 0);
        assertRow(rides.get(2), "2025-07-02", flat, "rides", 2, "passRides", 1);
        assertEquals(1, get(ADMIN, "/api/reports/ridership?" + range + "&routeId=" + distance).body().size());

        JsonNode rev = get(ADMIN, "/api/reports/revenue?" + range).expect(200).body();
        assertEquals(5, rev.size(), rev.toString());
        assertRow(rev.get(0), "2025-07-01", flat, "fareRevenue", 6_000, "penaltyRevenue", 0);
        assertRow(rev.get(1), "2025-07-01", distance, "fareRevenue", 5_000, "penaltyRevenue", 0);
        assertRow(rev.get(2), "2025-07-02", 0, "fareRevenue", 0, "passRevenue", 280_000);
        assertRow(rev.get(3), "2025-07-02", flat, "fareRevenue", 6_000, "passRevenue", 100_000);
        assertRow(rev.get(4), "2025-07-02", distance, "fareRevenue", 0, "penaltyRevenue", 15_000);
        assertEquals("T" + distance, rev.get(4).path("routeCode").asText());
        JsonNode interline = get(ADMIN, "/api/reports/revenue?" + range + "&routeId=0").body();
        assertEquals(1, interline.size());

        Reply s = get(ADMIN, "/api/reports/summary?" + range).expect(200);
        assertEquals(5, s.num("rides"));
        assertEquals(1, s.num("passRides"));
        assertEquals(17_000, s.num("fareRevenue"));
        assertEquals(15_000, s.num("penaltyRevenue"));
        assertEquals(380_000, s.num("passRevenue"));
        assertEquals(1_000_000, s.num("topUpTotal"));
        assertEquals(0, s.num("anomalies"));
        assertTrue(s.num("activeCards") >= 1);

        long banned = s.num("blacklistedCards");
        action(a.id(), "report-lost").expect(200);
        tx(a, 11, TxType.TAP_IN, 6_000, 582_000, flat, 1, d2, 0).expect(200);
        Reply after = get(ADMIN, "/api/reports/summary?" + range).expect(200);
        assertEquals(banned + 1, after.num("blacklistedCards"));
        assertEquals(s.num("activeCards") - 1, after.num("activeCards"));
        assertEquals(1, after.num("anomalies"));
        get(ADMIN, "/api/reports/summary?from=2025-07-02&to=2025-07-01").expect(400);
        assertEquals(0, get(ADMIN, "/api/reports/revenue?from=1999-01-01&to=1999-01-02").body().size());
    }

    private static void assertRow(JsonNode row, String date, int route, String f1, long v1, String f2, long v2) {
        assertEquals(date, row.path("date").asText(), row.toString());
        assertEquals(route, row.path("routeId").asInt(), row.toString());
        assertEquals(v1, row.path(f1).asLong(), row.toString());
        assertEquals(v2, row.path(f2).asLong(), row.toString());
    }

    @Test
    void editingFaresLaterDoesNotRewriteHistory() throws Exception {
        int flat = newRoute("FLAT", 6_000, 0, 6_000);
        int distance = newRoute("DISTANCE", 4_000, 1_000, 15_000);
        Card c = activeCard();
        topUp(c, 1, 100_000, 100_000).expect(200);
        tx(c, 2, TxType.TAP_IN, 0, 100_000, distance, 1, at(9, 8), 0).expect(200);
        tx(c, 3, TxType.TAP_IN, 21_000, 79_000, flat, 1, at(9, 9), PENALTY).expect(200);
        put(ADMIN, "/api/routes/" + distance, Map.of("code", "T" + distance, "name", "Đổi giá", "mode", "DISTANCE",
                "baseFare", 4_000, "farePerStation", 1_000, "maxFare", 18_000, "monthlyPassPrice", 100_000,
                "stations", List.of(Map.of("stationId", 1, "sequenceOrder", 1, "name", "A"),
                        Map.of("stationId", 3, "sequenceOrder", 2, "name", "C")))).expect(200);
        tx(c, 4, TxType.TAP_IN, 6_000, 73_000, flat, 1, at(9, 10), 0).expect(200);
        assertTrip(trips(c).get(0), "UNCLOSED", 0, 15_000, false);
        assertTrip(trips(c).get(1), "COMPLETED", 6_000, 0, false);
    }

    // ------------------------------------------------------------------ nhật ký kiểm toán

    @Test
    void auditLogIsSearchable() throws Exception {
        Card c = activeCard();
        action(c.id(), "lock").expect(200);
        Reply r = get(ADMIN, "/api/audit-logs?q=" + c.id() + "&action=CARD_LOCK").expect(200);
        assertEquals(1, r.num("total"));
        JsonNode e = r.at("items").get(0);
        assertEquals("admin", e.path("username").asText());
        assertEquals("ADMIN", e.path("role").asText());
        assertEquals(c.id(), e.path("target").asText());
        assertEquals("kiểm thử", e.path("detail").asText());
        assertTrue(e.path("success").asBoolean());
        assertEquals(19, e.path("time").asText().length());
        String today = java.time.LocalDate.now().toString();
        assertEquals(1, get(ADMIN, "/api/audit-logs?action=CARD_LOCK&q=" + c.id() + "&from=" + today + "&to=" + today)
                .num("total"));
        assertEquals(0, get(ADMIN, "/api/audit-logs?action=CARD_LOCK&q=" + c.id() + "&to=2020-01-01").num("total"));
        assertFalse(get(ADMIN, "/api/audit-logs?page=0&size=2").at("items").size() > 2);
        assertNull(audit("CARD_REVOKE", c.id()));
    }
}
