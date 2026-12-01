package com.buscard.backend.security;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

class LoginThrottleTest {

    private Instant now = Instant.parse("2026-12-01T00:00:00Z");

    private final LoginThrottle throttle = new LoginThrottle(new Clock() {
        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    });

    @Test
    void lockExpiresAfterFiveMinutesAndIsNotExtendedByFurtherAttempts() {
        for (int i = 0; i < 5; i++) {
            assertTrue(throttle.tryAttempt("a"));
        }
        assertFalse(throttle.tryAttempt("a"));
        assertTrue(throttle.tryAttempt("b"), "other usernames are unaffected");
        now = now.plus(Duration.ofMinutes(4));
        assertFalse(throttle.tryAttempt("a"));
        now = now.plus(Duration.ofMinutes(1));
        assertTrue(throttle.tryAttempt("a"));
    }

    @Test
    void parallelGuessesCannotExceedTheLimit() {
        long allowed = IntStream.range(0, 200).parallel().filter(i -> throttle.tryAttempt("a")).count();
        assertEquals(5, allowed);
    }
}
