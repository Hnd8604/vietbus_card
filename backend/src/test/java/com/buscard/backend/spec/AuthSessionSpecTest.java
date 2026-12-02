package com.buscard.backend.spec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.TestPropertySource;

/**
 * docs/API.md "Công khai": login returns {token,username,role,expiresAt}; wrong credentials 401 (journaled); five
 * consecutive failures lock that name for five minutes with 429. Runs in its own context so locking the seeded
 * accounts cannot disturb other classes.
 */
@TestPropertySource(properties = "spec.context=auth")
class AuthSessionSpecTest extends SpecSupport {

    @Test
    void loginReturnsTheContractFieldsAndTheTokenWorksUntilExpiresAt() {
        Res r = login(TERMINAL, "terminal123").expect(200);
        assertEquals("terminal", r.text("username"));
        assertEquals("TERMINAL", r.text("role"));
        String token = r.text("token");
        assertTrue(token != null && token.length() >= 20, "opaque random token");
        LocalDateTime expiresAt = LocalDateTime.parse(r.text("expiresAt"));
        assertTrue(expiresAt.isAfter(LocalDateTime.now(clock)), "expiresAt in the future");
        assertFalse(r.raw().contains("terminal123"));

        clock.freezeAt(expiresAt.minusMinutes(1));
        callAs(token, "GET", "/api/blacklist", null).expect(200);
        clock.freezeAt(expiresAt.plusSeconds(1));
        callAs(token, "GET", "/api/blacklist", null).expect(401);
        callAs(token, "POST", "/api/auth/logout", null).expect(401);
    }

    @Test
    void usernameIsCaseAndSpaceInsensitiveButPasswordIsNot() {
        login(" Admin ", "admin123").expect(200);
        login("admin", "ADMIN123").expect(401);
        login("admin", "admin123 ").expect(401);
        login("admin", "admin123").expect(200); // clears the failure count
    }

    @Test
    void fiveConsecutiveFailuresLockTheNameForFiveMinutesEvenForTheRightPassword() {
        long before = maxAuditId();
        for (int i = 0; i < 5; i++) {
            login(KIOSK, "sai-mat-khau-" + i).expect(401);
        }
        Res locked = login(KIOSK, "kiosk123");
        locked.expect(429);
        // case and padding variants are the same name
        login("KIOSK", "kiosk123").expect(429);
        login("  kiosk", "kiosk123").expect(429);
        // other names are unaffected
        login(TERMINAL, "terminal123").expect(200);

        clock.advance(Duration.ofMinutes(4));
        login(KIOSK, "kiosk123").expect(429);
        clock.advance(Duration.ofMinutes(1).plusSeconds(1));
        login(KIOSK, "kiosk123").expect(200);

        List<JsonNode> entries = auditSince(before);
        long failures = entries.stream().filter(e -> e.path("username").asText().equals(KIOSK)
                && !e.path("success").asBoolean(true)).count();
        assertTrue(failures >= 5 + 3, "every failure and every locked attempt journaled: " + entries);
        for (JsonNode e : entries) {
            assertFalse(e.toString().contains("sai-mat-khau"), "password in journal: " + e);
            assertFalse(e.toString().contains("kiosk123"), "password in journal: " + e);
        }
    }

    @Test
    void aSuccessResetsTheCountSoOnlyConsecutiveFailuresLock() {
        for (int i = 0; i < 4; i++) {
            login(TERMINAL, "wrong").expect(401);
        }
        login(TERMINAL, "terminal123").expect(200);
        for (int i = 0; i < 4; i++) {
            login(TERMINAL, "wrong").expect(401);
        }
        login(TERMINAL, "terminal123").expect(200);
    }

    @Test
    void unknownNamesAreThrottledAndAnsweredLikeWrongPasswords() {
        String ghost = "ghost" + seq();
        Res first = login(ghost, "x").expect(401);
        Res wrongPassword = login(TERMINAL, "definitely-wrong").expect(401);
        assertEquals(wrongPassword.text("error"), first.text("error"), "no hint which names exist");
        login(TERMINAL, "terminal123").expect(200);
        for (int i = 0; i < 4; i++) {
            login(ghost, "x").expect(401);
        }
        login(ghost, "x").expect(429);
    }

    @Test
    void parallelGuessesCannotExceedFiveAttempts() throws Exception {
        String name = "brute" + seq();
        List<Res> results = concurrently(20, i -> () -> login(name, "guess" + i));
        long tried = results.stream().filter(r -> r.status() == 401).count();
        long locked = results.stream().filter(r -> r.status() == 429).count();
        assertTrue(tried <= 5, "at most five guesses checked, got " + tried);
        assertEquals(20, tried + locked);
    }

    @Test
    void malformedLoginsAre400NotServerErrors() {
        callAs(null, "POST", "/api/auth/login", "{\"username\":\"admin\"}").expect(400);
        callAs(null, "POST", "/api/auth/login", "{\"username\":\"\",\"password\":\"x\"}").expect(400);
        callAs(null, "POST", "/api/auth/login", "not json").expect(400);
        callAs(null, "POST", "/api/auth/login", "{\"username\":\"" + "a".repeat(5000) + "\",\"password\":\"x\"}")
                .expect(400);
        callAs(null, "POST", "/api/auth/login", "{\"username\":[\"admin\"],\"password\":\"admin123\"}").expect(400);
    }
}
