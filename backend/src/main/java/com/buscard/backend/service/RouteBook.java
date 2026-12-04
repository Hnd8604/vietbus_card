package com.buscard.backend.service;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;

/**
 * Ảnh chụp mọi cấu hình tuyến từng có hiệu lực, dùng để xét bản ghi theo giá vé và trạm mà
 * máy có thể đã dùng chính đáng: máy có thể chạy bằng bảng lưu đệm một thời gian sau khi admin thay đổi, và đồng hồ
 * của nó chỉ chính xác đến phút.
 */
final class RouteBook {

    /** Một cấu hình còn được tính cho bản ghi lùi xa đến đâu, giống như với đối tượng hành khách. */
    static final Duration LOOKBACK = Duration.ofDays(30);
    /** Tiến xa đến đâu: đồng hồ máy chạy chậm, hoặc bản ghi ghi ngày ngay trước một thay đổi. */
    static final Duration LOOKAHEAD = Duration.ofHours(24);

    /** {@code config} có hiệu lực từ {@code from} (null: luôn luôn) đến {@code until} (null: vẫn còn). */
    record Span(RouteConfig config, Instant from, Instant until) {

        boolean overlaps(Instant start, Instant end) {
            return (from == null || !from.isAfter(end)) && (until == null || until.isAfter(start));
        }
    }

    private final Map<Integer, List<Span>> spans;
    private final ZoneId zone;

    RouteBook(Map<Integer, List<Span>> spans, ZoneId zone) {
        this.spans = spans;
        this.zone = zone;
    }

    /** Mọi cấu hình của tuyến có hiệu lực tại một thời điểm nào đó giữa {@code from} và {@code to}. */
    List<RouteConfig> within(int routeId, LocalDateTime from, LocalDateTime to) {
        Instant start = from.atZone(zone).toInstant();
        Instant end = to.atZone(zone).toInstant();
        List<RouteConfig> result = new ArrayList<>();
        for (Span s : spans.getOrDefault(routeId, List.of())) {
            if (s.overlaps(start, end)) {
                result.add(s.config());
            }
        }
        return result;
    }

    /** Các cấu hình mà bản ghi tạo lúc {@code time} có thể đã dùng để tính giá. */
    List<RouteConfig> around(int routeId, LocalDateTime time) {
        return within(routeId, time.minus(LOOKBACK), time.plus(LOOKAHEAD));
    }

    /** {@link #around} cho mọi tuyến. */
    List<RouteConfig> allAround(LocalDateTime time) {
        List<RouteConfig> result = new ArrayList<>();
        spans.keySet().forEach(id -> result.addAll(around(id, time)));
        return result;
    }

    /** True nếu có cấu hình nào của tuyến quanh {@code time} chứa trạm này. */
    boolean knownStop(int routeId, int stationId, LocalDateTime time) {
        return around(routeId, time).stream().anyMatch(c -> c.hasStation(stationId));
    }

    /**
     * Trong các cấu hình {@link #around} {@code time} khớp với {@code wanted}, lấy cấu hình cuối cùng có hiệu lực tại hoặc trước
     * {@code time}, nếu không thì cấu hình đầu tiên sau đó. Null nếu không có cái nào khớp.
     */
    RouteConfig latest(int routeId, LocalDateTime time, Predicate<RouteConfig> wanted) {
        Instant t = time.atZone(zone).toInstant();
        Instant start = time.minus(LOOKBACK).atZone(zone).toInstant();
        Instant end = time.plus(LOOKAHEAD).atZone(zone).toInstant();
        RouteConfig before = null;
        RouteConfig after = null;
        for (Span s : spans.getOrDefault(routeId, List.of())) {
            if (!s.overlaps(start, end) || !wanted.test(s.config())) {
                continue;
            }
            if (s.from() == null || !s.from().isAfter(t)) {
                before = s.config();
            } else if (after == null) {
                after = s.config();
            }
        }
        return before != null ? before : after;
    }

    /**
     * Cấu hình có hiệu lực lúc {@code time}; cấu hình đầu tiên nếu trước khi tuyến tồn tại, cấu hình cuối cùng nếu sau khi tuyến
     * bị xóa. Null với tuyến chưa từng tồn tại.
     */
    RouteConfig at(int routeId, LocalDateTime time) {
        List<Span> list = spans.get(routeId);
        if (list == null || list.isEmpty()) {
            return null;
        }
        Instant t = time.atZone(zone).toInstant();
        Span result = list.get(0);
        for (Span s : list) {
            if (s.from() == null || !s.from().isAfter(t)) {
                result = s;
            }
        }
        return result.config();
    }
}
