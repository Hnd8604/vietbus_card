package com.buscard.desktop.net;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.buscard.desktop.net.Api.Role;
import com.buscard.desktop.support.FakeBackend;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class BackendClientTest {

    FakeBackend server;
    BackendClient client;

    @BeforeEach
    void start() {
        server = new FakeBackend();
        client = new BackendClient(server.url());
    }

    @AfterEach
    void stop() {
        server.close();
    }

    @Test
    void loginYieldsRoleAndTokenUsedOnLaterCalls() {
        assertThrows(AuthRequiredException.class, () -> client.blacklist());
        assertEquals(Role.KIOSK, client.login("kiosk", "kiosk123").role());
        assertTrue(client.blacklist().isEmpty());
        client.logout();
        assertFalse(client.isLoggedIn());
        assertTrue(server.tokens.isEmpty());
    }

    @Test
    void wrongPasswordIsARejectionNotAnExpiredSession() {
        BackendRejectedException e = assertThrows(BackendRejectedException.class, () -> client.login("admin", "x"));
        assertEquals("Sai tên đăng nhập hoặc mật khẩu", e.getMessage());
        assertFalse(client.isLoggedIn());
    }

    @Test
    void lockedAccountIsNotReportedAsUnreachableBackend() {
        for (int i = 0; i < 5; i++) {
            assertEquals(401, assertThrows(BackendRejectedException.class, () -> client.login("kiosk", "x")).status());
        }
        BackendRejectedException e = assertThrows(BackendRejectedException.class,
                () -> client.login("kiosk", "kiosk123"));
        assertEquals(429, e.status());
        assertTrue(e.getMessage().contains("tạm khóa"), e.getMessage());
        assertFalse(client.isLoggedIn());
        server.failNext("GET /api/health", 429);
        assertTrue(client.isOnline());
    }

    @Test
    void expiredTokenAsksForLoginExactlyOnce() {
        AtomicInteger asked = new AtomicInteger();
        client.setOnAuthRequired(asked::incrementAndGet);
        client.login("admin", "admin123");
        server.expireTokens();
        assertThrows(AuthRequiredException.class, () -> client.routes());
        assertThrows(AuthRequiredException.class, () -> client.routes());
        assertEquals(1, asked.get());
        assertFalse(client.isLoggedIn());
        client.login("admin", "admin123");
        assertEquals(3, client.routes().size());
    }

    @Test
    void errorsAreClassified() {
        client.login("terminal", "terminal123");
        assertEquals(403, assertThrows(BackendRejectedException.class, () -> client.issuerPublicKey()).status());
        server.failNext("GET /api/routes", 503);
        assertThrows(BackendUnavailableException.class, () -> client.routes());
        server.setDown(true);
        assertThrows(BackendUnavailableException.class, () -> client.routes());
        assertFalse(client.isOnline());
        server.setDown(false);
        assertTrue(client.isOnline());
        assertNull(client.card("NOPE"));
    }

    @Test
    void serverErrorIsDistinguishedFromALostConnection() {
        client.login("admin", "admin123");
        server.failNext("GET /api/routes", 502);
        assertThrows(ServerErrorException.class, () -> client.routes());
        server.setDown(true);
        BackendUnavailableException down = assertThrows(BackendUnavailableException.class, () -> client.routes());
        assertFalse(down instanceof ServerErrorException);
    }

    @Test
    void invalidServerAddressIsRefused() {
        assertThrows(IllegalArgumentException.class, () -> client.setBaseUrl("not a url"));
        assertEquals(server.url(), client.getBaseUrl());
    }
}
