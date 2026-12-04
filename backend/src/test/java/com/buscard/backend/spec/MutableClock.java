package com.buscard.backend.spec;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;

/** Đồng hồ mà test có thể dịch chuyển. Mặc định là đồng hồ hệ thống; {@link #reset()} quay về đó. */
public final class MutableClock extends Clock {

    private volatile Instant fixed;
    private volatile Duration offset = Duration.ZERO;

    @Override
    public ZoneId getZone() {
        return ZoneId.systemDefault();
    }

    @Override
    public Clock withZone(ZoneId zone) {
        if (zone.equals(getZone())) {
            return this;
        }
        throw new UnsupportedOperationException("tests run in the system zone");
    }

    @Override
    public Instant instant() {
        Instant f = fixed;
        return f != null ? f : Instant.now().plus(offset);
    }

    public boolean moved() {
        return fixed != null || !offset.isZero();
    }

    public void advance(Duration d) {
        if (fixed != null) {
            fixed = fixed.plus(d);
        } else {
            offset = offset.plus(d);
        }
    }

    public void freezeAt(LocalDateTime local) {
        fixed = local.atZone(getZone()).toInstant();
    }

    public void reset() {
        fixed = null;
        offset = Duration.ZERO;
    }
}
