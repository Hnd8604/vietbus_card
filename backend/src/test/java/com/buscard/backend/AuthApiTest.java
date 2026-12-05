package com.buscard.backend;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.buscard.backend.repo.AuthTokenRepository;
import com.buscard.backend.repo.UserRepository;
import com.buscard.backend.security.Hashes;
import com.fasterxml.jackson.databind.JsonNode;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpMethod;

class AuthApiTest extends ApiTestSupport {

    @Autowired
    private AuthTokenRepository tokenRepository;

    @Autowired
    private UserRepository userRepository;

    @Test
    void healthIsPublic() throws Exception {
        assertEquals("UP", get(null, "/api/health").expect(200).text("status"));
    }

    @Test
    void loginReturnsTokenValidForTwelveHoursAndOnlyItsHashIsStored() throws Exception {
        Reply r = login("admin", "admin123").expect(200);
        assertEquals("admin", r.text("username"));
        assertEquals("ADMIN", r.text("role"));
        LocalDateTime expires = LocalDateTime.parse(r.text("expiresAt"));
        assertTrue(expires.isAfter(LocalDateTime.now().plusHours(11)));
        assertTrue(expires.isBefore(LocalDateTime.now().plusHours(12).plusMinutes(1)));

        String token = r.text("token");
        assertFalse(tokenRepository.existsById(token));
        assertTrue(tokenRepository.existsById(Hashes.sha256Hex(token)));
        String hash = userRepository.findById("admin").orElseThrow().getPasswordHash();
        assertTrue(hash.startsWith("$2"), "password must be BCrypt hashed");
        assertNotEquals(token, login("admin", "admin123").expect(200).text("token"));
    }

    @Test
    void wrongCredentialsAreRejectedAndJournaled() throws Exception {
        login("ghost-user", "whatever").expect(401);
        JsonNode entry = audit("LOGIN_FAILED", "ghost-user");
        assertNotNull(entry);
        assertFalse(entry.path("success").asBoolean());
        post(null, "/api/auth/login", Map.of("username", "admin")).expect(400);
        post(null, "/api/auth/login", "{not json").expect(400);
    }

    @Test
    void fiveFailuresLockTheUsernameEvenForTheRightPassword() throws Exception {
        // tên đăng nhập không tồn tại bị khóa y như tên thật, nên các tài khoản dùng chung vẫn dùng được cho các test khác
        for (int i = 0; i < 5; i++) {
            login("locked-user", "bad" + i).expect(401);
        }
        login("locked-user", "bad").expect(429);
        assertNotNull(audit("LOGIN_LOCKED", "locked-user"));
        login("admin", "admin123").expect(200);
    }

    @Test
    void successfulLoginResetsTheFailureCount() throws Exception {
        for (int round = 0; round < 2; round++) {
            for (int i = 0; i < 4; i++) {
                login("terminal", "bad").expect(401);
            }
            login("terminal", "terminal123").expect(200);
        }
    }

    @Test
    void missingForgedExpiredAndLoggedOutTokensAre401() throws Exception {
        get(null, "/api/routes").expect(401);
        callWithToken("forged", HttpMethod.GET, "/api/routes", null).expect(401);

        String token = login("kiosk", "kiosk123").expect(200).text("token");
        callWithToken(token, HttpMethod.GET, "/api/routes", null).expect(200);
        callWithToken(token, HttpMethod.POST, "/api/auth/logout", null).expect(204);
        callWithToken(token, HttpMethod.GET, "/api/routes", null).expect(401);
        post(null, "/api/auth/logout", null).expect(401);

        String expired = login("kiosk", "kiosk123").expect(200).text("token");
        var row = tokenRepository.findById(Hashes.sha256Hex(expired)).orElseThrow();
        row.setExpiresAt(Instant.now().minusSeconds(1));
        tokenRepository.save(row);
        callWithToken(expired, HttpMethod.GET, "/api/routes", null).expect(401);
    }

    /** Các cột: phương thức, đường dẫn, rồi A/K/T cho các vai trò được phép đi qua. */
    @ParameterizedTest
    @CsvSource({
            "GET,/api/routes,AKT", "GET,/api/fares/quote,AKT", "GET,/api/passes/pricing,AKT",
            "POST,/api/routes,A", "PUT,/api/routes/1,A", "DELETE,/api/routes/64999,A",
            // Q2: máy bán vé mất quyền xem danh sách, và chỉ truy cập một hành khách khi có phiên chủ thẻ (ở đây không có)
            "POST,/api/passengers,A", "GET,/api/passengers,A", "GET,/api/passengers/64999,A",
            "PUT,/api/passengers/64999,A", "PUT,/api/passengers/64999/photo,A", "GET,/api/passengers/64999/photo,A",
            "POST,/api/cards,A", "GET,/api/cards,A", "GET,/api/cards/NOPE,AKT", "PUT,/api/cards/NOPE/sync,AK",
            "GET,/api/cards/NOPE/challenge,AKT", "POST,/api/cards/NOPE/holder-session,AK",
            "POST,/api/cards/NOPE/fraud-report,AKT",
            "PUT,/api/cards/NOPE/passenger,A",
            "POST,/api/cards/NOPE/lock,A", "POST,/api/cards/NOPE/unlock,A", "POST,/api/cards/NOPE/report-lost,A",
            "POST,/api/cards/NOPE/cancel-lost,A", "POST,/api/cards/NOPE/revoke,A", "POST,/api/cards/NOPE/reissue,A",
            "GET,/api/blacklist,AKT", "POST,/api/blacklist,A", "DELETE,/api/blacklist/NOPE,A",
            "GET,/api/issuer/public-key,AK", "POST,/api/issuer/sign,AKT",
            "POST,/api/transactions,AKT", "GET,/api/transactions,A", "GET,/api/transactions/card/NOPE,A",
            "GET,/api/trips?cardId=NOPE,A", "GET,/api/trips,A",
            "GET,/api/reports/ridership,A", "GET,/api/reports/revenue,A", "GET,/api/reports/summary,A",
            "GET,/api/audit-logs,A", "GET,/api/unknown,A",
            // quản lý tài khoản; /api/auth/me cho mọi tài khoản; cổng hành khách không cho nhân viên nào ("-")
            "GET,/api/users,A", "POST,/api/users,A", "GET,/api/users/admin,A", "PUT,/api/users/admin,A",
            "POST,/api/users/admin/reset-password,A", "GET,/api/auth/me,AKT", "POST,/api/auth/change-password,AKT",
            "GET,/api/portal/me,-", "GET,/api/portal/trips,-", "GET,/api/portal/cards/NOPE/transactions,-",
            "POST,/api/portal/cards/NOPE/report-lost,-",
    })
    void roleMatrix(String method, String path, String allowed) throws Exception {
        HttpMethod m = HttpMethod.valueOf(method);
        Object body = m == HttpMethod.POST || m == HttpMethod.PUT ? "{}" : null;
        call(null, m, path, body).expect(401);
        for (String user : new String[] {ADMIN, KIOSK, TERMINAL}) {
            int status = call(user, m, path, body).status();
            if (allowed.indexOf(Character.toUpperCase(user.charAt(0))) >= 0) {
                assertTrue(status != 401 && status != 403 && status < 500, user + " got " + status);
            } else {
                assertEquals(403, status, user);
            }
        }
    }

    @Test
    void deniedAccessIsJournaledWithTheCaller() throws Exception {
        get(TERMINAL, "/api/audit-logs").expect(403);
        JsonNode entry = audit("ACCESS_DENIED", "/api/audit-logs");
        assertNotNull(entry);
        assertEquals("terminal", entry.path("username").asText());
        assertEquals("TERMINAL", entry.path("role").asText());
    }

    @Test
    void errorsUseTheContractBody() throws Exception {
        assertTrue(get(ADMIN, "/api/unknown").expect(404).at("error").isTextual());
        assertTrue(get(ADMIN, "/api/cards?page=-1").expect(400).at("error").isTextual());
        assertTrue(get(ADMIN, "/api/cards?status=NOPE").expect(400).at("error").isTextual());
        assertTrue(call(ADMIN, HttpMethod.DELETE, "/api/health", null).expect(405).at("error").isTextual());
    }
}
