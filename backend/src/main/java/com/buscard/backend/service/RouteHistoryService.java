package com.buscard.backend.service;

import com.buscard.backend.domain.BusRouteEntity;
import com.buscard.backend.domain.RouteVersionEntity;
import com.buscard.backend.repo.BusRouteRepository;
import com.buscard.backend.repo.RouteVersionRepository;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Service;

/**
 * Giữ mọi cấu hình tuyến đã từng có, để bản ghi được xét theo giá vé và trạm có hiệu lực quanh thời điểm
 * nó được tạo chứ không theo bảng hôm nay. Bên gọi cung cấp giao dịch.
 */
@Service
public class RouteHistoryService {

    private final RouteVersionRepository versions;
    private final BusRouteRepository routes;
    private final Clock clock;

    public RouteHistoryService(RouteVersionRepository versions, BusRouteRepository routes, Clock clock) {
        this.versions = versions;
        this.routes = routes;
        this.clock = clock;
    }

    /** Sau khi tuyến được tạo hoặc thay đổi: cấu hình của nó có hiệu lực từ bây giờ. */
    void recordCurrent(BusRouteEntity route) {
        versions.save(new RouteVersionEntity(route, clock.instant()));
    }

    /**
     * Trước khi tuyến bị thay đổi hoặc xóa: tuyến có từ trước khi có lịch sử được lưu cấu hình hiện tại làm
     * phiên bản đầu tiên.
     */
    void ensureHistory(BusRouteEntity route) {
        if (!versions.existsByRouteId(route.getRouteId())) {
            versions.save(new RouteVersionEntity(route, Instant.EPOCH));
        }
    }

    /** Tuyến đã bị xóa: cấu hình cuối cùng hết hiệu lực từ bây giờ. Lịch sử vẫn được giữ. */
    void recordDeleted(int routeId) {
        versions.findFirstByRouteIdOrderByIdDesc(routeId).ifPresent(v -> v.setDeletedAt(clock.instant()));
    }

    /**
     * Mọi cấu hình của mọi tuyến theo thời gian. Phiên bản đầu tiên của tuyến được coi là có hiệu lực từ đầu, giống
     * cấu hình hiện tại của tuyến chưa có lịch sử: bản ghi ghi ngày trước khi tuyến được lập là do
     * đồng hồ máy chạy chậm, không phải do tuyến chưa tồn tại.
     */
    RouteBook book() {
        Map<Integer, List<RouteBook.Span>> spans = new HashMap<>();
        List<RouteVersionEntity> all = versions.findAllByOrderByRouteIdAscIdAsc();
        for (int i = 0; i < all.size(); i++) {
            RouteVersionEntity v = all.get(i);
            List<RouteBook.Span> list = spans.computeIfAbsent(v.getRouteId(), k -> new ArrayList<>());
            RouteVersionEntity next = i + 1 < all.size() && all.get(i + 1).getRouteId() == v.getRouteId()
                    ? all.get(i + 1) : null;
            Instant from = list.isEmpty() ? null : v.getEffectiveFrom();
            Instant until = v.getDeletedAt() != null ? v.getDeletedAt() : next == null ? null : next.getEffectiveFrom();
            list.add(new RouteBook.Span(RouteConfig.of(v), from, until));
        }
        for (BusRouteEntity r : routes.findAllByOrderByRouteIdAsc()) {
            spans.computeIfAbsent(r.getRouteId(), k -> new ArrayList<>(List.of(new RouteBook.Span(RouteConfig.of(r),
                    null, null))));
        }
        return new RouteBook(spans, clock.getZone());
    }

    /**
     * Mã của mọi tuyến theo thời gian, theo cùng các phiên bản như {@link #book()}. Phiên bản lưu trước khi bắt đầu lưu mã
     * được tính với mã hiện tại của tuyến.
     */
    public RouteCodes codes() {
        Map<Integer, String> current = new HashMap<>();
        routes.findAllByOrderByRouteIdAsc().forEach(r -> current.put(r.getRouteId(), r.getCode()));
        Map<Integer, List<RouteCodes.Entry>> history = new HashMap<>();
        for (RouteVersionEntity v : versions.findAllByOrderByRouteIdAscIdAsc()) {
            List<RouteCodes.Entry> list = history.computeIfAbsent(v.getRouteId(), k -> new ArrayList<>());
            list.add(new RouteCodes.Entry(list.isEmpty() ? null : v.getEffectiveFrom(),
                    v.getCode() != null ? v.getCode() : current.get(v.getRouteId())));
        }
        current.forEach((id, code) -> history.computeIfAbsent(id,
                k -> new ArrayList<>(List.of(new RouteCodes.Entry(null, code)))));
        return new RouteCodes(history, clock.getZone());
    }
}
