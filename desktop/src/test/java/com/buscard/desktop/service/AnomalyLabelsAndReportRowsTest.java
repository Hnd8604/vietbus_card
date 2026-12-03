package com.buscard.desktop.service;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.buscard.desktop.net.Api.Revenue;
import com.buscard.desktop.net.Api.Ridership;
import com.buscard.desktop.support.DesktopTest;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.SortedMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/** Q8: every backend anomaly code is shown in Vietnamese; reports tolerate several rows per date and route. */
class AnomalyLabelsAndReportRowsTest extends DesktopTest {

    /** Repository root, whether tests run from the module or from the root. */
    private static Path repo() {
        Path here = Path.of("").toAbsolutePath();
        return Files.isDirectory(here.resolve("docs")) ? here : here.getParent();
    }

    /** Constants of the backend's {@code Anomaly} enum, read from its source. */
    private static List<String> backendAnomalyCodes() throws IOException {
        String src = Files.readString(repo().resolve(
                "backend/src/main/java/com/buscard/backend/service/Anomaly.java"));
        Matcher m = Pattern.compile("enum\\s+Anomaly\\s*\\{([^;]*);").matcher(src);
        assertTrue(m.find(), "không đọc được enum Anomaly");
        return Arrays.stream(m.group(1).split(",")).map(String::trim).filter(s -> !s.isEmpty()).toList();
    }

    @Test
    void everyBackendAnomalyCodeHasAVietnameseLabel() throws IOException {
        List<String> codes = backendAnomalyCodes();
        assertTrue(codes.containsAll(List.of("UNKNOWN_STOP", "TIME_REGRESSION", "COUNTER_GAP_STALE",
                "BALANCE_MISMATCH", "COUNTER_GAP", "FARE_MISMATCH")), codes.toString());
        String api = Files.readString(repo().resolve("docs/API.md"));
        for (String code : codes) {
            String label = Labels.code(code);
            assertFalse(label.isBlank(), code);
            assertFalse(label.equals(code), "thiếu nhãn cho mã bất thường " + code);
            assertTrue(api.contains("`" + code + "`"), code + " không có trong docs/API.md");
        }
        assertEquals(codes.size(), codes.stream().map(Labels::code).distinct().count(), "hai mã trùng nhãn");
    }

    @Test
    void newAnomalyCodesReadCorrectlyAlsoWhenCombined() {
        assertEquals("Tuyến/trạm không tồn tại", Labels.anomaly("UNKNOWN_STOP"));
        assertEquals("Thời gian lùi quá 24 giờ", Labels.anomaly("TIME_REGRESSION"));
        assertEquals("Thiếu giao dịch trước quá 72 giờ", Labels.anomaly("COUNTER_GAP_STALE"));
        assertEquals("Thiếu giao dịch trước quá 72 giờ, Thẻ trong danh sách đen, Tuyến/trạm không tồn tại, "
                + "Thời gian lùi quá 24 giờ",
                Labels.anomaly("COUNTER_GAP_STALE,BLACKLISTED_CARD,UNKNOWN_STOP,TIME_REGRESSION"));
    }

    private static Map<String, Object> row(Object... kv) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) {
            m.put((String) kv[i], kv[i + 1]);
        }
        return m;
    }

    @Test
    void routeCodeChangedDuringTheDayKeepsEveryRowAndSumsByDay() {
        String day = TODAY.toString();
        String before = TODAY.minusDays(1).toString();
        List<Map<String, Object>> rides = new ArrayList<>(List.of(
                row("date", before, "routeId", 7, "routeCode", "07", "rides", 5, "passRides", 1),
                row("date", day, "routeId", 7, "routeCode", "07", "rides", 10, "passRides", 4),
                row("date", day, "routeId", 7, "routeCode", "07A", "rides", 6, "passRides", 2),
                row("date", day, "routeId", 9, "routeCode", "09", "rides", 3, "passRides", 0)));
        List<Map<String, Object>> revenue = new ArrayList<>(List.of(
                row("date", day, "routeId", 7, "routeCode", "07", "fareRevenue", 30_000, "penaltyRevenue", 0,
                        "passRevenue", 200_000),
                row("date", day, "routeId", 7, "routeCode", "07A", "fareRevenue", 20_000, "penaltyRevenue", 5_000,
                        "passRevenue", 0),
                row("date", day, "routeId", 0, "routeCode", "LIEN_TUYEN", "fareRevenue", 0, "penaltyRevenue", 0,
                        "passRevenue", 400_000),
                row("date", before, "routeId", 7, "routeCode", "07", "fareRevenue", 7_000, "penaltyRevenue", 0,
                        "passRevenue", 0)));
        server.samples.put("ridership", rides);
        server.samples.put("revenue", revenue);

        List<Ridership> r = app.backend.ridership(TODAY.minusDays(1), TODAY, null);
        List<Revenue> v = app.backend.revenue(TODAY.minusDays(1), TODAY, null);
        assertEquals(4, r.size());
        assertEquals(4, v.size());
        assertEquals(List.of("07", "07A"), r.stream().filter(x -> x.date().equals(TODAY) && x.routeId() == 7)
                .map(Ridership::routeCode).toList());

        SortedMap<LocalDate, long[]> rideDays = ReportTotals.ridesByDay(r);
        assertEquals(List.of(TODAY.minusDays(1), TODAY), List.copyOf(rideDays.keySet()));
        assertArrayEquals(new long[] {4, 1}, rideDays.get(TODAY.minusDays(1)));
        assertArrayEquals(new long[] {6 + 4 + 3, 4 + 2}, rideDays.get(TODAY));

        SortedMap<LocalDate, long[]> revenueDays = ReportTotals.revenueByDay(v);
        assertEquals(List.of(TODAY.minusDays(1), TODAY), List.copyOf(revenueDays.keySet()));
        assertArrayEquals(new long[] {50_000, 5_000, 600_000}, revenueDays.get(TODAY));
        assertArrayEquals(new long[] {7_000, 0, 0}, revenueDays.get(TODAY.minusDays(1)));
        long rowsTotal = v.stream().mapToLong(Revenue::total).sum();
        long daysTotal = revenueDays.values().stream().mapToLong(a -> a[0] + a[1] + a[2]).sum();
        assertEquals(rowsTotal, daysTotal);
    }
}
