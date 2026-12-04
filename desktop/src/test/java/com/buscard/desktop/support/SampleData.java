package com.buscard.desktop.support;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Dữ liệu báo cáo soạn sẵn cho test và ảnh chụp màn hình: 7 ngày x 3 tuyến. */
public final class SampleData {

    private SampleData() {
    }

    private static Map<String, Object> row(Object... kv) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) {
            m.put((String) kv[i], kv[i + 1]);
        }
        return m;
    }

    public static void fillReports(FakeBackend server, LocalDate today) {
        List<Map<String, Object>> rides = new ArrayList<>();
        List<Map<String, Object>> revenue = new ArrayList<>();
        int[][] routes = {{1, 320}, {32, 260}, {86, 180}};
        for (int d = 6; d >= 0; d--) {
            for (int[] r : routes) {
                int n = r[1] + (d * 37 + r[0] * 13) % 120;
                String date = today.minusDays(d).toString();
                String code = r[0] < 10 ? "0" + r[0] : "" + r[0];
                rides.add(row("date", date, "routeId", r[0], "routeCode", code, "rides", n, "passRides", n / 3));
                revenue.add(row("date", date, "routeId", r[0], "routeCode", code, "fareRevenue", n * 5_000,
                        "penaltyRevenue", r[0] == 86 ? 60_000 : 0, "passRevenue", n * 1_200));
            }
            revenue.add(row("date", today.minusDays(d).toString(), "routeId", 0, "routeCode", "LIEN_TUYEN",
                    "fareRevenue", 0, "penaltyRevenue", 0, "passRevenue", 560_000));
        }
        server.samples.put("ridership", rides);
        server.samples.put("revenue", revenue);
        server.samples.put("summary", List.of(row("rides", 5934, "passRides", 1975, "fareRevenue", 29_670_000,
                "penaltyRevenue", 420_000, "passRevenue", 11_040_000, "topUpTotal", 45_200_000, "activeCards", 1284,
                "blacklistedCards", 7, "anomalies", 3)));
        server.samples.put("trips", List.of(
                row("id", 1, "cardId", "BC2026000001", "routeId", 86, "routeCode", "86", "boardStation", 8601,
                        "boardStationName", "Ga Hà Nội", "boardTime", today + "T07:30:00", "alightStation", 8604,
                        "alightStationName", "Âu Cơ", "alightTime", today + "T07:55:00", "stops", 3, "fare", 12_500,
                        "penalty", 0, "passUsed", false, "status", "COMPLETED"),
                row("id", 2, "cardId", "BC2026000002", "routeId", 86, "routeCode", "86", "boardStation", 8602,
                        "boardStationName", "Bờ Hồ", "boardTime", today + "T08:10:00", "alightStation", null,
                        "alightStationName", null, "alightTime", null, "stops", null, "fare", 0, "penalty", 0,
                        "passUsed", false, "status", "OPEN"),
                row("id", 3, "cardId", "BC2026000003", "routeId", 1, "routeCode", "01", "boardStation", 101,
                        "boardStationName", "Bến xe Gia Lâm", "boardTime", today + "T08:12:00", "alightStation", null,
                        "alightStationName", null, "alightTime", null, "stops", null, "fare", 0, "penalty", 0,
                        "passUsed", true, "status", "COMPLETED")));
        server.samples.put("audit", List.of(
                row("id", 3, "time", today + "T08:00:00", "username", "admin", "role", "ADMIN", "action", "LOGIN",
                        "target", "admin", "detail", "Đăng nhập", "success", true),
                row("id", 2, "time", today + "T07:58:00", "username", "kiosk", "role", "KIOSK", "action",
                        "ISSUER_SIGN", "target", "BC2026000001", "detail", "TOP_UP 100000", "success", true),
                row("id", 1, "time", today + "T07:50:00", "username", "admin", "role", null, "action", "LOGIN",
                        "target", "admin", "detail", "Sai mật khẩu", "success", false)));
    }
}
