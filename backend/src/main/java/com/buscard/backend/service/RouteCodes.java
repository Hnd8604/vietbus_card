package com.buscard.backend.service;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * The code each route had over time, so trips and reports of a deleted route, or of a route id used again for
 * another route, show the code in force when the ride happened.
 */
public final class RouteCodes {

    /** {@code code} from {@code from} (null: always) until the next entry of the same route. */
    record Entry(Instant from, String code) {
    }

    private final Map<Integer, List<Entry>> history;
    private final ZoneId zone;

    RouteCodes(Map<Integer, List<Entry>> history, ZoneId zone) {
        this.history = history;
        this.zone = zone;
    }

    /** The code in force at {@code time}: the first one before the route existed, the last one after it ended. */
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

    /** True if the route's code changes at some moment of {@code day}, so rows of that day need the exact time. */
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
