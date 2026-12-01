package com.buscard.desktop.service;

import com.buscard.common.CardConstants.Category;
import com.buscard.desktop.net.Api.Route;
import com.buscard.desktop.net.Api.Station;

/** Same fare rules as the backend, so a terminal can charge offline. */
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

    /** FLAT: the fare. DISTANCE: minimum balance to board. */
    public static long boarding(Route route, Category category) {
        return discounted(route.baseFare(), category);
    }

    /** Charged when a DISTANCE trip on {@code route} was never closed. */
    public static long penalty(Route route, Category category) {
        return discounted(route.maxFare(), category);
    }

    /** {@code from} null (station no longer on the route): the maximum fare. */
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
