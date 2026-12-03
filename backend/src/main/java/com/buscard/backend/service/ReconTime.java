package com.buscard.backend.service;

import com.buscard.backend.domain.TransactionEntity;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * The time a record is reconciled at. The time in a record is the terminal's claim, so a record cannot be judged
 * earlier than the records the card made before it: the reconciliation time is the later of its own time and the
 * latest time of the received records with a smaller counter. A smaller record counts at most up to when the backend
 * received it (plus the clock tolerance), so a record dated in the future does not drag the records after it along.
 */
final class ReconTime {

    /** A record this much older than its reconciliation time is flagged {@code TIME_REGRESSION}. */
    static final Duration REGRESSION_LIMIT = Duration.ofHours(24);
    static final Duration CLOCK_TOLERANCE = Duration.ofMinutes(5);

    private ReconTime() {
    }

    /** @param inCounterOrder every record of one card, by counter */
    static Map<Long, LocalDateTime> byCounter(List<TransactionEntity> inCounterOrder, ZoneId zone) {
        Map<Long, LocalDateTime> result = new HashMap<>();
        LocalDateTime latest = null;
        for (TransactionEntity t : inCounterOrder) {
            LocalDateTime own = t.getTxTime();
            result.put(t.getTxCounter(), latest != null && latest.isAfter(own) ? latest : own);
            LocalDateTime received = LocalDateTime.ofInstant(t.getRecordedAt().plus(CLOCK_TOLERANCE), zone);
            LocalDateTime credible = own.isAfter(received) ? received : own;
            if (latest == null || credible.isAfter(latest)) {
                latest = credible;
            }
        }
        return result;
    }

    static boolean regressed(TransactionEntity t, LocalDateTime recon) {
        return t.getTxTime().plus(REGRESSION_LIMIT).isBefore(recon);
    }
}
