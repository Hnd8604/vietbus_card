package com.buscard.backend.service;

import com.buscard.backend.domain.TransactionEntity;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.Set;
import java.util.stream.Collectors;

/** Reconciliation anomaly codes, in the order they are written into a transaction. */
enum Anomaly {
    BALANCE_MISMATCH, COUNTER_GAP, COUNTER_GAP_STALE, BLACKLISTED_CARD, FUTURE_TIME, UNAUTHORIZED_TOP_UP, UNAUTHORIZED_PASS,
    PASS_PRICE_MISMATCH, FARE_MISMATCH, PASS_NOT_FOUND, UNKNOWN_STOP, TIME_REGRESSION;

    static Set<Anomaly> of(TransactionEntity t) {
        Set<Anomaly> set = EnumSet.noneOf(Anomaly.class);
        if (t.getAnomaly() != null) {
            Arrays.stream(t.getAnomaly().split(",")).map(Anomaly::valueOf).forEach(set::add);
        }
        return set;
    }

    static void set(TransactionEntity t, Set<Anomaly> set) {
        t.setAnomaly(set.isEmpty() ? null : set.stream().map(Enum::name).collect(Collectors.joining(",")));
    }
}
