package com.buscard.backend.spec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.TestPropertySource;

/**
 * Báo cáo theo docs/API.md, tính tay trên một bộ dữ liệu đã biết trong context riêng: hai tuyến riêng (đồng hạng
 * và theo chặng), ba đối tượng, vé tháng, tiền phạt, vượt qua nửa đêm, đến muộn và xáo trộn, một khoản chuyển
 * và một lần nạp trái phép. Báo cáo tính theo thời gian trên thẻ, không theo thời gian đến.
 */
@TestPropertySource(properties = "spec.context=reports")
class ReportSpecTest extends SpecSupport {

    static final int FLAT = 701;
    static final int DIST = 702;
    static final LocalDate D0 = LocalDate.of(2025, 6, 9);
    static final LocalDate D1 = LocalDate.of(2025, 6, 10);
    static final LocalDate D2 = LocalDate.of(2025, 6, 11);
    static final LocalDate D3 = LocalDate.of(2025, 6, 12);

    private static final Map<Integer, Map<String, Object>> DATA = new HashMap<>();
    private Map<String, Object> data;

    private static Map<String, Object> route(int id, String mode, long base, long perStation, long max, long pass,
                                             int stations) {
        Map<String, Object> m = new HashMap<>();
        m.put("routeId", id);
        m.put("code", "SP" + id);
        m.put("name", "Tuyến báo cáo " + id);
        m.put("mode", mode);
        m.put("baseFare", base);
        m.put("farePerStation", perStation);
        m.put("maxFare", max);
        m.put("monthlyPassPrice", pass);
        List<Map<String, Object>> st = new ArrayList<>();
        for (int i = 1; i <= stations; i++) {
            st.add(Map.of("stationId", id * 10 + i, "sequenceOrder", i, "name", "Trạm " + id + "-" + i));
        }
        m.put("stations", st);
        return m;
    }

    private static int st(int route, int seq) {
        return route * 10 + seq;
    }

    private static LocalDateTime at(LocalDate d, int h, int m) {
        return d.atTime(h, m);
    }

    private void postAll(SimCard c, List<Rec> recs, int[] order) {
        for (int i : order) {
            postRec(i % 2 == 0 ? TERMINAL : KIOSK, recs.get(i - 1)).expect(200);
        }
        assertEquals(recs.size(), txOf(c.id).size());
    }

    @BeforeEach
    void dataset() {
        data = DATA.computeIfAbsent(port, p -> build());
    }

    private Map<String, Object> build() {
        post(ADMIN, "/api/routes", route(FLAT, "FLAT", 10_000, 0, 10_000, 200_000, 3)).expect(200);
        post(ADMIN, "/api/routes", route(DIST, "DISTANCE", 4_000, 1_000, 9_000, 300_000, 6)).expect(200);
        long passFlat = get(ADMIN, "/api/passes/pricing?type=SINGLE_ROUTE&routeId=" + FLAT + "&category=NORMAL")
                .expect(200).num("price");
        long passInterStudent = get(ADMIN, "/api/passes/pricing?type=INTERLINE&category=STUDENT").expect(200)
                .num("price");
        long penaltyNormal = get(ADMIN, "/api/fares/quote?routeId=" + DIST + "&category=NORMAL").expect(200)
                .num("penalty");
        long penaltyStudent = get(ADMIN, "/api/fares/quote?routeId=" + DIST + "&category=STUDENT").expect(200)
                .num("penalty");
        // các con số trong hợp đồng làm căn cứ cho phép tính tay bên dưới
        assertEquals(200_000, passFlat);
        assertEquals(140_000, passInterStudent);
        assertEquals(9_000, penaltyNormal);
        assertEquals(4_500, penaltyStudent);

        // ---- N: NORMAL
        SimCard n = activeCard("NORMAL");
        signTopUp(KIOSK, n.id, 200_000, at(D1, 7, 0)).expect(200);
        signTopUp(KIOSK, n.id, 100_000, at(D2, 13, 0)).expect(200);
        // Q2: lần mua vé tháng cũng có chữ ký bên phát hành
        signPass(KIOSK, n.id, PASS_SINGLE, FLAT, D2.plusDays(30), 200_000, at(D2, 13, 5), null).expect(200);
        List<Rec> nr = List.of(
                n.next(TOP_UP, 200_000, 0, 0, at(D1, 7, 0), 0),                                  // 1
                n.next(TAP_IN, 10_000, FLAT, st(FLAT, 1), at(D1, 8, 0), 0),                       // 2
                n.next(TAP_IN, 0, DIST, st(DIST, 1), at(D1, 9, 0), 0),                            // 3
                n.next(TAP_OUT, 7_000, DIST, st(DIST, 4), at(D1, 9, 30), 0),                      // 4
                n.next(TAP_IN, 0, DIST, st(DIST, 2), at(D1, 23, 50), 0),                          // 5
                n.next(TAP_OUT, 8_000, DIST, st(DIST, 6), at(D2, 0, 10), 0),                      // 6
                n.next(TAP_IN, 0, DIST, st(DIST, 1), at(D2, 10, 0), 0),                           // 7 quên quẹt
                n.next(TAP_IN, 9_000 + 10_000, FLAT, st(FLAT, 2), at(D2, 12, 0), FLAG_PENALTY),   // 8
                n.next(TOP_UP, 100_000, 0, 0, at(D2, 13, 0), 0),                                  // 9
                n.next(BUY_PASS, 200_000, FLAT, 0, at(D2, 13, 5), PASS_SINGLE),                   // 10
                n.next(TAP_IN, 0, FLAT, st(FLAT, 3), at(D2, 14, 0), FLAG_PASS_USED));             // 11
        for (int i : new int[] {11, 8, 3, 1, 9, 5, 2, 10, 4, 7, 6}) {
            Rec r = nr.get(i - 1);
            if (i == 10) {
                postPass(KIOSK, r, "SINGLE_ROUTE", FLAT, D2.plusDays(30)).expect(200);
            } else {
                postRec(i % 2 == 0 ? TERMINAL : KIOSK, r).expect(200);
            }
        }
        // gửi lại và giả mạo không thay đổi gì
        postRec(TERMINAL, nr.get(7)).expect(200);
        SimCard forger = new SimCard(n.id);
        forger.counter = 11;
        forger.balance = n.balance;
        postRec(TERMINAL, forger.next(TAP_IN, 10_000, FLAT, st(FLAT, 1), at(D2, 15, 0), 0)).expect(403);

        // ---- S: STUDENT
        SimCard s = activeCard("STUDENT");
        signTopUp(KIOSK, s.id, 50_000, at(D1, 7, 30)).expect(200);
        signTopUp(KIOSK, s.id, 150_000, at(D2, 9, 0)).expect(200);
        signPass(KIOSK, s.id, PASS_INTERLINE, 0, D2.plusDays(30), 140_000, at(D2, 9, 5), null).expect(200); // Q2
        List<Rec> sr = List.of(
                s.next(TOP_UP, 50_000, 0, 0, at(D1, 7, 30), 0),                                   // 1
                s.next(TAP_IN, 5_000, FLAT, st(FLAT, 1), at(D1, 8, 15), 0),                       // 2
                s.next(TAP_IN, 0, DIST, st(DIST, 3), at(D1, 18, 0), 0),                           // 3 quên quẹt
                s.next(TAP_IN, 4_500, DIST, st(DIST, 1), at(D2, 8, 0), FLAG_PENALTY),             // 4 vẫn mở
                s.next(TOP_UP, 150_000, 0, 0, at(D2, 9, 0), 0),                                   // 5
                s.next(BUY_PASS, 140_000, 0, 0, at(D2, 9, 5), PASS_INTERLINE));                   // 6
        for (int i : new int[] {4, 1, 2, 6, 3, 5}) {
            Rec r = sr.get(i - 1);
            if (i == 6) {
                postPass(KIOSK, r, "INTERLINE", 0, D2.plusDays(30)).expect(200);
            } else {
                postRec(TERMINAL, r).expect(200);
            }
        }

        // ---- E: ELDERLY đi miễn phí; quẹt ở hai bên khoảng thời gian và ở cả hai lần nửa đêm
        SimCard e = activeCard("ELDERLY");
        List<Rec> er = List.of(
                e.next(TAP_IN, 0, FLAT, st(FLAT, 1), at(D0, 23, 59), 0),
                e.next(TAP_IN, 0, FLAT, st(FLAT, 1), at(D1, 10, 0), 0),
                e.next(TAP_IN, 0, FLAT, st(FLAT, 1), at(D2, 23, 59), 0),
                e.next(TAP_IN, 0, FLAT, st(FLAT, 1), at(D3, 0, 0), 0));
        postAll(e, er, new int[] {4, 3, 2, 1});

        // ---- T: nạp có trả tiền, rồi cấp lại thẻ; khoản chuyển sang T2 không phải tiền nộp vào
        SimCard t = activeCard("NORMAL");
        signTopUp(KIOSK, t.id, 20_000, at(D1, 11, 0)).expect(200);
        postRec(KIOSK, t.next(TOP_UP, 20_000, 0, 0, at(D1, 11, 0), 0)).expect(200);
        SimCard t2 = new SimCard(newCardId());
        post(ADMIN, "/api/cards/" + t.id + "/reissue", Map.of("newCardId", t2.id, "publicKeyBase64",
                t2.publicKeyBase64(), "cardExpiry", today().plusYears(2).toString(), "reason", "hỏng"))
                .expect(200);
        activate(t2.id);
        sign(ADMIN, t2.id, INS_TOP_UP, topUpPayload(20_000, at(D2, 12, 0)), "TRANSFER").expect(200);
        JsonNode transfer = postRec(KIOSK, t2.next(TOP_UP, 20_000, 0, 0, at(D2, 12, 0), 0)).expect(200).body();
        assertEquals(null, anomaly(transfer));

        // ---- U: lần nạp không ai cho phép
        SimCard u = activeCard("NORMAL");
        postRec(KIOSK, u.next(TOP_UP, 30_000, 0, 0, at(D1, 12, 0), 0)).expect(200);

        Map<String, Object> m = new HashMap<>();
        m.put("n", n.id);
        m.put("s", s.id);
        m.put("e", e.id);
        m.put("eKeys", e.keys);
        return m;
    }

    // ------------------------------------------------------------------ hàm hỗ trợ

    private static String key(JsonNode row) {
        return row.path("date").asText() + "/" + row.path("routeId").asInt();
    }

    /** Các dòng theo khóa ngày/tuyến với các trường số được nêu, bỏ các dòng mà mọi trường đều bằng 0. */
    private Map<String, List<Long>> rows(String path, String... fields) {
        Map<String, List<Long>> out = new TreeMap<>();
        for (JsonNode row : get(ADMIN, path).expect(200).body()) {
            List<Long> v = new ArrayList<>();
            boolean any = false;
            for (String f : fields) {
                v.add(row.path(f).asLong());
                any |= row.path(f).asLong() != 0;
            }
            if (any) {
                String k = key(row);
                assertTrue(!out.containsKey(k), "one row per date and route: " + k);
                out.put(k, v);
            }
        }
        return out;
    }

    private static Map<String, List<Long>> expected(Object... kv) {
        Map<String, List<Long>> m = new TreeMap<>();
        for (int i = 0; i < kv.length; i += 2) {
            List<Long> v = new ArrayList<>();
            for (long x : (long[]) kv[i + 1]) {
                v.add(x);
            }
            m.put((String) kv[i], v);
        }
        return m;
    }

    private static long[] v(long... x) {
        return x;
    }

    private static String k(LocalDate d, int route) {
        return d + "/" + route;
    }

    private JsonNode summary(String query) {
        return get(ADMIN, "/api/reports/summary" + query).expect(200).body();
    }

    private void assertSummary(JsonNode s, long rides, long passRides, long fare, long penalty, long pass, long topUp,
                               long anomalies) {
        assertEquals(rides, s.path("rides").asLong(), "rides " + s);
        assertEquals(passRides, s.path("passRides").asLong(), "passRides " + s);
        assertEquals(fare, s.path("fareRevenue").asLong(), "fareRevenue " + s);
        assertEquals(penalty, s.path("penaltyRevenue").asLong(), "penaltyRevenue " + s);
        assertEquals(pass, s.path("passRevenue").asLong(), "passRevenue " + s);
        assertEquals(topUp, s.path("topUpTotal").asLong(), "topUpTotal " + s);
        assertEquals(anomalies, s.path("anomalies").asLong(), "anomalies " + s);
    }

    // ------------------------------------------------------------------ lượt khách

    @Test
    void ridershipCountsBoardingsByBoardingDayAndRoute() {
        assertEquals(expected(
                        k(D1, FLAT), v(3, 0), k(D1, DIST), v(3, 0),
                        k(D2, FLAT), v(3, 1), k(D2, DIST), v(2, 0)),
                rows("/api/reports/ridership?from=" + D1 + "&to=" + D2, "rides", "passRides"));
    }

    @Test
    void midnightTapsFallOnTheirOwnDayAndRangesAreInclusive() {
        assertEquals(expected(k(D0, FLAT), v(1, 0)), rows("/api/reports/ridership?from=" + D0 + "&to=" + D0,
                "rides", "passRides"));
        assertEquals(expected(k(D3, FLAT), v(1, 0)), rows("/api/reports/ridership?from=" + D3 + "&to=" + D3,
                "rides", "passRides"));
        assertEquals(expected(k(D2, FLAT), v(3, 1), k(D2, DIST), v(2, 0)),
                rows("/api/reports/ridership?from=" + D2 + "&to=" + D2, "rides", "passRides"));
    }

    @Test
    void routeFilter() {
        assertEquals(expected(k(D1, DIST), v(3, 0), k(D2, DIST), v(2, 0)),
                rows("/api/reports/ridership?from=" + D1 + "&to=" + D2 + "&routeId=" + DIST, "rides", "passRides"));
        Map<String, List<Long>> interline = rows("/api/reports/revenue?from=" + D1 + "&to=" + D2 + "&routeId=0",
                "fareRevenue", "penaltyRevenue", "passRevenue");
        assertEquals(expected(k(D2, 0), v(0, 0, 140_000)), interline);
        for (JsonNode row : get(ADMIN, "/api/reports/ridership?from=" + D1 + "&to=" + D2 + "&routeId=" + FLAT)
                .expect(200).body()) {
            assertEquals(FLAT, row.path("routeId").asInt());
            assertEquals("SP" + FLAT, row.path("routeCode").asText());
        }
    }

    // ------------------------------------------------------------------ doanh thu

    @Test
    void revenueSeparatesFaresPenaltiesAndPassesAndPenaltyGoesToTheForgottenRoute() {
        Map<String, List<Long>> rows = rows("/api/reports/revenue?from=" + D1 + "&to=" + D2,
                "fareRevenue", "penaltyRevenue", "passRevenue");
        // mọi số tiền khi thẻ bị trừ; lần quẹt xuống 00:10 ngày D2 có thể ghi vào D1 (lên xe) hoặc D2 (trừ tiền)
        long fareD1Dist = rows.getOrDefault(k(D1, DIST), List.of(0L, 0L, 0L)).get(0);
        long fareD2Dist = rows.getOrDefault(k(D2, DIST), List.of(0L, 0L, 0L)).get(0);
        assertEquals(7_000 + 8_000, fareD1Dist + fareD2Dist, rows.toString());
        assertTrue(fareD1Dist == 7_000 || fareD1Dist == 15_000, rows.toString());

        assertEquals(List.of(15_000L, 0L, 0L), rows.get(k(D1, FLAT)), rows.toString());
        assertEquals(List.of(10_000L, 0L, 200_000L), rows.get(k(D2, FLAT)), "penalty is not flat-route money: " + rows);
        assertEquals(13_500L, rows.get(k(D2, DIST)).get(1), "both penalties belong to the distance route: " + rows);
        assertEquals(List.of(0L, 0L, 140_000L), rows.get(k(D2, 0)), rows.toString());
        assertEquals(0L, rows.get(k(D1, DIST)).get(1));
        assertEquals(5, rows.size(), rows.toString());
    }

    // ------------------------------------------------------------------ tổng hợp

    @Test
    void summaryOverTheRange() {
        JsonNode s = summary("?from=" + D1 + "&to=" + D2);
        assertSummary(s, 11, 1, 40_000, 13_500, 340_000, 520_000, 1);
        assertEquals(5, s.path("activeCards").asLong(), "N, S, E, T2, U are active; T is replaced: " + s);
        assertEquals(2, s.path("blacklistedCards").asLong(), "T (replaced) and U (fraud): " + s);
    }

    @Test
    void summaryPerDay() {
        assertSummary(summary("?from=" + D1 + "&to=" + D1), 6, 0, 22_000 + 0, 0, 0, 270_000, 1);
        assertSummary(summary("?from=" + D2 + "&to=" + D2), 5, 1, 18_000, 13_500, 340_000, 250_000, 0);
    }

    @Test
    void summaryWithoutBoundsCoversEverything() {
        assertSummary(summary(""), 13, 1, 40_000, 13_500, 340_000, 520_000, 1);
    }

    @Test
    void reportsUseCardTimeNotArrivalTime() {
        String day = today().toString();
        assertSummary(summary("?from=" + day + "&to=" + day), 0, 0, 0, 0, 0, 0, 0);
        assertEquals(0, get(ADMIN, "/api/reports/ridership?from=" + day + "&to=" + day).expect(200).body().size());
    }

    @Test
    void summaryAgreesWithTheDailyReports() {
        String range = "?from=" + D0 + "&to=" + D3;
        long rides = 0;
        long passRides = 0;
        for (JsonNode r : get(ADMIN, "/api/reports/ridership" + range).expect(200).body()) {
            rides += r.path("rides").asLong();
            passRides += r.path("passRides").asLong();
        }
        long fare = 0;
        long penalty = 0;
        long pass = 0;
        for (JsonNode r : get(ADMIN, "/api/reports/revenue" + range).expect(200).body()) {
            fare += r.path("fareRevenue").asLong();
            penalty += r.path("penaltyRevenue").asLong();
            pass += r.path("passRevenue").asLong();
        }
        JsonNode s = summary(range);
        assertEquals(rides, s.path("rides").asLong());
        assertEquals(passRides, s.path("passRides").asLong());
        assertEquals(fare, s.path("fareRevenue").asLong());
        assertEquals(penalty, s.path("penaltyRevenue").asLong());
        assertEquals(pass, s.path("passRevenue").asLong());
    }

    @Test
    void invertedRangeIs400() {
        get(ADMIN, "/api/reports/summary?from=" + D2 + "&to=" + D1).expect(400);
        get(ADMIN, "/api/reports/ridership?from=" + D2 + "&to=" + D1).expect(400);
        get(ADMIN, "/api/reports/revenue?from=" + D2 + "&to=" + D1).expect(400);
        get(ADMIN, "/api/reports/revenue?from=2025-13-01").expect(400);
        get(ADMIN, "/api/reports/revenue?routeId=abc").expect(400);
    }

    // ------------------------------------------------------------------ chuyến đi

    private List<JsonNode> trips(String cardId) {
        List<JsonNode> out = new ArrayList<>();
        get(ADMIN, "/api/trips?cardId=" + cardId + "&size=100").expect(200).at("items").forEach(out::add);
        out.sort((a, b) -> a.path("boardTime").asText().compareTo(b.path("boardTime").asText()));
        return out;
    }

    private static void assertTrip(JsonNode t, int route, String boardTime, String status, long fare, long penalty,
                                   boolean pass) {
        String where = t.toString();
        assertEquals(route, t.path("routeId").asInt(), where);
        assertEquals(boardTime, t.path("boardTime").asText().substring(0, 16), where);
        assertEquals(status, t.path("status").asText(), where);
        assertEquals(fare, t.path("fare").asLong(), "fare " + where);
        assertEquals(penalty, t.path("penalty").asLong(), "penalty " + where);
        assertEquals(pass, t.path("passUsed").asBoolean(), where);
    }

    @Test
    void tripsOfTheNormalCardPairTapsDespiteShuffledArrival() {
        List<JsonNode> t = trips((String) data.get("n"));
        assertEquals(6, t.size(), t.toString());
        assertTrip(t.get(0), FLAT, D1 + "T08:00", "COMPLETED", 10_000, 0, false);
        assertTrip(t.get(1), DIST, D1 + "T09:00", "COMPLETED", 7_000, 0, false);
        assertEquals(3, t.get(1).path("stops").asInt());
        assertEquals(st(DIST, 4), t.get(1).path("alightStation").asInt());
        assertTrip(t.get(2), DIST, D1 + "T23:50", "COMPLETED", 8_000, 0, false);
        assertEquals(4, t.get(2).path("stops").asInt());
        assertEquals(D2 + "T00:10", t.get(2).path("alightTime").asText().substring(0, 16));
        assertTrip(t.get(3), DIST, D2 + "T10:00", "UNCLOSED", 0, 9_000, false);
        assertTrip(t.get(4), FLAT, D2 + "T12:00", "COMPLETED", 10_000, 0, false);
        assertTrip(t.get(5), FLAT, D2 + "T14:00", "COMPLETED", 0, 0, true);
        assertEquals("Trạm " + DIST + "-1", t.get(3).path("boardStationName").asText());
        assertEquals("SP" + DIST, t.get(3).path("routeCode").asText());
    }

    @Test
    void studentPenaltyIsDiscountedAndAMissingTapOutLeavesTheTripOpen() {
        List<JsonNode> t = trips((String) data.get("s"));
        assertEquals(3, t.size(), t.toString());
        assertTrip(t.get(0), FLAT, D1 + "T08:15", "COMPLETED", 5_000, 0, false);
        assertTrip(t.get(1), DIST, D1 + "T18:00", "UNCLOSED", 0, 4_500, false);
        assertTrip(t.get(2), DIST, D2 + "T08:00", "OPEN", 0, 0, false);
    }

    @Test
    void tripListFilters() {
        String n = (String) data.get("n");
        JsonNode byRoute = get(ADMIN, "/api/trips?cardId=" + n + "&routeId=" + DIST).expect(200).body();
        assertEquals(3, byRoute.path("total").asLong());
        JsonNode byDay = get(ADMIN, "/api/trips?from=" + D1 + "&to=" + D1 + "&routeId=" + FLAT).expect(200).body();
        assertEquals(3, byDay.path("total").asLong(), "N, S and E boarded the flat route on D1: " + byDay);
        JsonNode paged = get(ADMIN, "/api/trips?cardId=" + n + "&page=1&size=4").expect(200).body();
        assertEquals(6, paged.path("total").asLong());
        assertEquals(2, paged.path("items").size());
        get(KIOSK, "/api/trips?cardId=" + data.get("e")).expect(403); // Q2: cần phiên chủ thẻ
        SimCard elderly = new SimCard((String) data.get("e"), (java.security.KeyPair) data.get("eKeys"));
        elderly.counter = 4;
        asHolderOf(elderly);
        JsonNode kiosk = get(KIOSK, "/api/trips?cardId=" + data.get("e")).expect(200).body();
        assertEquals(4, kiosk.path("total").asLong());
    }

    @Test
    void transactionAndTripDateFiltersAreInclusiveToTheMinuteBeforeMidnight() {
        String e = (String) data.get("e");
        for (LocalDate d : List.of(D0, D1, D2, D3)) {
            String range = "&from=" + d + "&to=" + d;
            assertEquals(1, get(ADMIN, "/api/transactions?cardId=" + e + range).expect(200).num("total"), d.toString());
            assertEquals(1, get(ADMIN, "/api/trips?cardId=" + e + range).expect(200).num("total"), d.toString());
        }
        assertEquals(4, get(ADMIN, "/api/transactions?cardId=" + e + "&from=" + D0 + "&to=" + D3).expect(200)
                .num("total"));
        assertEquals(2, get(ADMIN, "/api/transactions?cardId=" + data.get("n") + "&type=TOP_UP").expect(200)
                .num("total"));
    }

    @Test
    void tripMoneyAddsUpToRevenueForTheWholePeriod() {
        long tripMoney = 0;
        for (JsonNode t : get(ADMIN, "/api/trips?from=" + D0 + "&to=" + D3 + "&size=500").expect(200).at("items")) {
            tripMoney += t.path("fare").asLong() + t.path("penalty").asLong();
        }
        JsonNode s = summary("?from=" + D0 + "&to=" + D3);
        assertEquals(s.path("fareRevenue").asLong() + s.path("penaltyRevenue").asLong(), tripMoney);
    }
}
