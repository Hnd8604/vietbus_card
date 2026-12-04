package com.buscard.desktop.service;

import com.buscard.desktop.net.Api.Revenue;
import com.buscard.desktop.net.Api.Ridership;
import java.time.LocalDate;
import java.util.List;
import java.util.SortedMap;
import java.util.TreeMap;

/**
 * Tổng theo ngày cho biểu đồ báo cáo.
 *
 * <p>Backend có thể trả nhiều dòng cho cùng ngày và tuyến (mỗi mã tuyến có hiệu lực trong ngày một dòng), nên
 * các dòng được cộng theo ngày và không bao giờ dùng khóa (ngày, tuyến).
 */
public final class ReportTotals {

    private ReportTotals() {
    }

    /** Theo ngày, theo thứ tự ngày: {@code [lượt trả tiền, lượt vé tháng]}. */
    public static SortedMap<LocalDate, long[]> ridesByDay(List<Ridership> rows) {
        SortedMap<LocalDate, long[]> days = new TreeMap<>();
        for (Ridership r : rows) {
            long[] day = days.computeIfAbsent(r.date(), k -> new long[2]);
            day[0] += r.rides() - r.passRides();
            day[1] += r.passRides();
        }
        return days;
    }

    /** Theo ngày, theo thứ tự ngày: {@code [doanh thu vé lượt, doanh thu tiền phạt, doanh thu vé tháng]}. */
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
