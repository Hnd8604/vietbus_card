package com.buscard.desktop.support;

import com.buscard.common.BusCardClient;
import com.buscard.common.CardConstants.Category;
import com.buscard.common.CardInfo;
import com.buscard.desktop.AppContext;
import com.buscard.desktop.net.Api.Route;
import com.buscard.desktop.net.Api.Station;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.LocalDateTime;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.io.TempDir;

/** Full service stack against a fake HTTP backend and real simulated cards; data goes to a temp directory. */
public abstract class DesktopTest {

    protected static final String PIN = "123456";
    protected static final LocalDate TODAY = LocalDate.now();
    protected static final LocalDateTime NOW = LocalDateTime.now().withSecond(0).withNano(0);
    protected static final LocalDate EXPIRY = TODAY.plusYears(5);

    @TempDir
    protected Path dir;
    protected FakeBackend server;
    protected AppContext app;

    @BeforeEach
    void startStack() {
        server = new FakeBackend();
        app = new AppContext(server.url(), dir);
        login("admin");
        app.sync.runOnce();
    }

    @AfterEach
    void stopStack() {
        app.close();
        server.close();
    }

    protected void login(String user) {
        app.backend.login(user, user + "123");
    }

    /** A new blank card in the slot (the previous one is ejected). */
    protected BusCardClient blank(String slot) {
        app.slots.insertSavedSimulatedCard(slot);
        return app.slots.getClient();
    }

    protected BusCardClient issued(String cardId, Category category, long balance) {
        return issued(cardId, category, balance, null);
    }

    protected BusCardClient issued(String cardId, Category category, long balance, byte[] photo) {
        long passenger = server.addPassenger("Hành khách " + cardId, category, photo);
        BusCardClient client = blank(cardId);
        app.admin.issue(client, cardId, EXPIRY, passenger, PIN);
        if (balance > 0) {
            app.kiosk.topUp(client, String.valueOf(balance), PIN, NOW);
        }
        return client;
    }

    protected Route route(int id) {
        return app.routes.find(id);
    }

    protected Station station(int routeId, int index) {
        return route(routeId).stations().get(index);
    }

    protected CardInfo info() {
        return app.slots.getClient().getInfo();
    }
}
