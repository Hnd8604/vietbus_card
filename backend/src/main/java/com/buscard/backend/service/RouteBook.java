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
 * A snapshot of every route configuration in force at some time, used to judge records by the fares and stops a
 * terminal may rightly have used: it can run on a cached table for a while after an admin change, and its clock
 * only has minute precision.
 */
final class RouteBook {

    /** How far back a configuration still counts for a record, as for passenger categories. */
    static final Duration LOOKBACK = Duration.ofDays(30);
    /** How far ahead: a terminal clock running behind, or a record dated just before a change. */
    static final Duration LOOKAHEAD = Duration.ofHours(24);

    /** {@code config} in force from {@code from} (null: always) until {@code until} (null: still). */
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

    /** Every configuration of the route in force at some moment between {@code from} and {@code to}. */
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

    /** The configurations a record made at {@code time} may have been priced with. */
    List<RouteConfig> around(int routeId, LocalDateTime time) {
        return within(routeId, time.minus(LOOKBACK), time.plus(LOOKAHEAD));
    }

    /** {@link #around} for every route. */
    List<RouteConfig> allAround(LocalDateTime time) {
        List<RouteConfig> result = new ArrayList<>();
        spans.keySet().forEach(id -> result.addAll(around(id, time)));
        return result;
    }

    /** True if some configuration of the route around {@code time} has the stop. */
    boolean knownStop(int routeId, int stationId, LocalDateTime time) {
        return around(routeId, time).stream().anyMatch(c -> c.hasStation(stationId));
    }

    /**
     * Of the configurations {@link #around} {@code time} that match {@code wanted}, the last one in force at or before
     * {@code time}, else the first one after it. Null if none matches.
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
     * The configuration in force at {@code time}; the first one before the route existed, the last one after it was
     * deleted. Null for a route that never existed.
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
