package com.buscard.desktop.net;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

    import com.buscard.common.CardConstants.Category;
    import com.buscard.desktop.support.FakeBackend;
    import com.buscard.desktop.support.FlakyProxy;
    import org.junit.jupiter.api.AfterEach;
    import org.junit.jupiter.api.BeforeEach;
    import org.junit.jupiter.api.Test;

/**
 * docs/API.md: logout, DELETE and PUT .../photo answer 204 without a body (FakeBackend answers 200 {}; the proxy
 * rewrites those answers as the real backend sends them).
 */
class SpecNoContentTest {

    private FakeBackend server;
    private FlakyProxy proxy;
    private BackendClient client;

    @BeforeEach
    void start() {
        server = new FakeBackend();
        proxy = new FlakyProxy(server.url());
        client = new BackendClient(proxy.url());
        client.login("admin", "admin123");
    }

    @AfterEach
    void stop() {
        proxy.close();
        server.close();
    }

    @Test
    void commandsWithoutDataAccept204() {
        long id = server.addPassenger("Ảnh", Category.NORMAL, null);
        client.putPhoto(id, new byte[] {1, 2, 3});
        assertArrayEquals(new byte[] {1, 2, 3}, client.photo(id));
        server.block("X1", "thử", "MANUAL");
        client.removeFromBlacklist("X1");
        assertTrue(client.blacklist().isEmpty());
        client.deleteRoute(32);
        assertEquals(2, client.routes().size());
        client.logout();
        assertFalse(client.isLoggedIn());
        assertTrue(server.tokens.isEmpty());
    }
}
