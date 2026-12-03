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
 * Keeps every configuration a route has had, so a record is judged by the fares and stops in force around the time
 * it was made rather than by today's table. The caller provides the transaction.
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

    /** After a route was created or changed: its configuration is in force from now. */
    void recordCurrent(BusRouteEntity route) {
        versions.save(new RouteVersionEntity(route, clock.instant()));
    }

    /**
     * Before a route is changed or deleted: a route from before the history existed gets its configuration as the
     * first version.
     */
    void ensureHistory(BusRouteEntity route) {
        if (!versions.existsByRouteId(route.getRouteId())) {
            versions.save(new RouteVersionEntity(route, Instant.EPOCH));
        }
    }

    /** The route was deleted: its last configuration stops being in force now. The history stays. */
    void recordDeleted(int routeId) {
        versions.findFirstByRouteIdOrderByIdDesc(routeId).ifPresent(v -> v.setDeletedAt(clock.instant()));
    }

    /**
     * Every route's configurations over time. The first version of a route counts as in force from the start, as
     * does the current configuration of a route without history: a record dated before the route was set up comes
     * from a terminal clock running behind, not from a route that did not exist.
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
     * Every route's code over time, by the same versions as {@link #book()}. A version stored before codes were kept
     * counts with the route's current code.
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
