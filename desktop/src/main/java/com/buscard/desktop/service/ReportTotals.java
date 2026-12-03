package com.buscard.desktop.service;

import com.buscard.desktop.net.Api.Revenue;
import com.buscard.desktop.net.Api.Ridership;
import java.time.LocalDate;
import java.util.List;
import java.util.SortedMap;
import java.util.TreeMap;

/**
 * Daily totals for the report charts.
 *
 * <p>The backend may return several rows for the same date and route (one per route code in force that day), so
 * rows are summed by date and never keyed by (date, route).
 */
public final class ReportTotals {

    private ReportTotals() {
    }

    /** Per day, in date order: {@code [paid rides, pass rides]}. */
    public static SortedMap<LocalDate, long[]> ridesByDay(List<Ridership> rows) {
        SortedMap<LocalDate, long[]> days = new TreeMap<>();
        for (Ridership r : rows) {
            long[] day = days.computeIfAbsent(r.date(), k -> new long[2]);
            day[0] += r.rides() - r.passRides();
            day[1] += r.passRides();
        }
        return days;
    }

    /** Per day, in date order: {@code [fare revenue, penalty revenue, pass revenue]}. */
    public static SortedMap<LocalDate, long[]> revenueByDay(List<Revenue> rows) {
        SortedMap<LocalDate, long[]> days = new TreeMap<>();
        for (Revenue r : rows) {
            long[] day = days.computeIfAbsent(r.date(), k -> new long[3]);
            day[0] += r.fareRevenue();
            day[1] += r.penaltyRevenue();
            day[2] += r.passRevenue();
        }
        return days;
    }
}
