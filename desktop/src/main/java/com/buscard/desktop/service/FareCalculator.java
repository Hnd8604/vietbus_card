package com.buscard.desktop.service;

import com.buscard.common.CardConstants.Category;
import com.buscard.desktop.net.Api.Route;
import com.buscard.desktop.net.Api.Station;

/** Cùng quy tắc giá vé như backend, để máy quẹt có thể trừ tiền khi ngoại tuyến. */
public final class FareCalculator {

    private FareCalculator() {
    }

    public static int percent(Category category) {
        return switch (category) {
            case NORMAL -> 100;
            case STUDENT -> 50;
            case ELDERLY, DISABLED -> 0;
        };
    }

    /** FLAT: giá vé. DISTANCE: số dư tối thiểu để được lên xe. */
    public static long boarding(Route route, Category category) {
        return discounted(route.baseFare(), category);
    }

    /** Trừ khi một chuyến DISTANCE trên {@code route} chưa từng đóng. */
    public static long penalty(Route route, Category category) {
        return discounted(route.maxFare(), category);
    }

    /** {@code from} null (trạm không còn trên tuyến): giá tối đa. */
    public static long distance(Route route, Station from, Station to, Category category) {
        if (from == null) {
            return penalty(route, category);
        }
        int stops = Math.abs(to.sequenceOrder() - from.sequenceOrder());
        return discounted(Math.min(route.maxFare(), route.baseFare() + stops * route.farePerStation()), category);
    }

    private static long discounted(long amount, Category category) {
        return amount * percent(category) / 100;
    }
}
