package com.buscard.backend.security;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.stereotype.Component;

/** Khóa tên đăng nhập trong năm phút sau năm lần đăng nhập sai liên tiếp. */
@Component
public class LoginThrottle {

    public static final int MAX_FAILURES = 5;
    public static final Duration LOCK_TIME = Duration.ofMinutes(5);
    private static final int MAX_TRACKED = 10_000;

    private record Attempts(int count, Instant last) {
    }

    private final Clock clock;
    private final Map<String, Attempts> attempts = new ConcurrentHashMap<>();

    public LoginThrottle(Clock clock) {
        this.clock = clock;
    }

    /**
     * Đếm một lần thử trước khi kiểm tra mật khẩu, để các lần đoán song song không vượt quá giới hạn.
     *
     * @return false nếu tên đăng nhập đang bị khóa
     */
    public boolean tryAttempt(String username) {
        Instant now = clock.instant();
        if (attempts.size() >= MAX_TRACKED) {
            attempts.values().removeIf(a -> expired(a, now));
        }
        boolean[] allowed = {false};
        attempts.compute(username, (u, a) -> {
            if (a == null || expired(a, now)) {
                allowed[0] = true;
                return new Attempts(1, now);
            }
            if (a.count() >= MAX_FAILURES) {
                return a;
            }
            allowed[0] = true;
            return new Attempts(a.count() + 1, now);
        });
        return allowed[0];
    }

    public void succeeded(String username) {
        attempts.remove(username);
    }

    private static boolean expired(Attempts a, Instant now) {
        return !now.isBefore(a.last().plus(LOCK_TIME));
    }
}
