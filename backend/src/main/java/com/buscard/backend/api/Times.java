package com.buscard.backend.api;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;

/** API date-times are local, to the second. */
final class Times {

    private Times() {
    }

    static LocalDateTime local(Instant instant) {
        return instant == null ? null
                : LocalDateTime.ofInstant(instant, ZoneId.systemDefault()).truncatedTo(ChronoUnit.SECONDS);
    }
}
