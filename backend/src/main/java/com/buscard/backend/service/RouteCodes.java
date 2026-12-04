package com.buscard.backend.service;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Mã mà mỗi tuyến đã có theo thời gian, để chuyến đi và báo cáo của tuyến đã xóa, hoặc của id tuyến được dùng lại cho
 * tuyến khác, hiển thị mã có hiệu lực khi chuyến đi diễn ra.
 */
public final class RouteCodes {

    /** {@code code} từ {@code from} (null: luôn luôn) đến mục kế tiếp của cùng tuyến. */
    record Entry(Instant from, String code) {
    }

    private final Map<Integer, List<Entry>> history;
    private final ZoneId zone;

    RouteCodes(Map<Integer, List<Entry>> history, ZoneId zone) {
        this.history = history;
        this.zone = zone;
    }

    /** Mã có hiệu lực lúc {@code time}: mã đầu tiên nếu trước khi tuyến tồn tại, mã cuối cùng nếu sau khi tuyến kết thúc. */
    public String at(int routeId, LocalDateTime time) {
        List<Entry> list = history.get(routeId);
        if (list == null || list.isEmpty()) {
            return null;
        }
        Instant t = time.atZone(zone).toInstant();
        String result = list.get(0).code();
        for (Entry e : list) {
            if (e.from() == null || !e.from().isAfter(t)) {
                result = e.code();
            }
        }
        return result;
    }

    /** True nếu mã tuyến thay đổi vào một thời điểm nào đó của {@code day}, nên các dòng của ngày đó cần thời gian chính xác. */
    public boolean changesOn(int routeId, LocalDate day) {
        List<Entry> list = history.getOrDefault(routeId, List.of());
        Instant start = day.atStartOfDay(zone).toInstant();
        Instant end = day.plusDays(1).atStartOfDay(zone).toInstant();
        String before = at(routeId, day.atStartOfDay());
        for (Entry e : list) {
            if (e.from() != null && e.from().isAfter(start) && e.from().isBefore(end)
                    && !Objects.equals(e.code(), before)) {
                return true;
            }
        }
        return false;
    }
}
