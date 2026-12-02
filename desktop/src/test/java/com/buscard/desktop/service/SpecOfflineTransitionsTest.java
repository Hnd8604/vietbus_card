package com.buscard.desktop.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.buscard.common.BusCardClient;
import com.buscard.common.CardConstants.Category;
import com.buscard.common.CardConstants.RouteMode;
import com.buscard.common.TxRecord;
import com.buscard.desktop.AppContext;
import com.buscard.desktop.net.OfflineTxQueue;
import com.buscard.desktop.net.OfflineTxQueue.PendingTx;
import com.buscard.desktop.service.TerminalService.TapResult;
import com.buscard.desktop.service.TransactionService.Status;
import com.buscard.desktop.support.FlakyProxy;
import com.buscard.desktop.support.FlakyProxy.Fault;
import com.buscard.desktop.support.SpecSupport;
import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * Spec 4, 7, 8 and D7: a terminal keeps working when the backend dies or answers late, never loses a card-signed
 * transaction and delivers every card's transactions in counter order exactly once.
 */
class SpecOfflineTransitionsTest extends SpecSupport {

    private FlakyProxy proxy;

    @BeforeEach
    void throughProxy() {
        proxy = new FlakyProxy(server.url());
        app.backend.setBaseUrl(proxy.url());
    }

    @AfterEach
    void closeProxy() {
        proxy.close();
    }

    private TapResult flat(BusCardClient c, int minute) {
        return in(c, 1, 0, AT.plusMinutes(minute));
    }

    private void assertDeliveredInOrder(String cardId) {
        List<Long> order = server.received.stream().filter(t -> t.cardId().equals(cardId)).map(TxRecord::counter)
                .distinct().toList();
        List<Long> sorted = new ArrayList<>(order);
        sorted.sort(null);
        assertEquals(sorted, order, cardId + " delivered out of counter order");
    }

    // ------------------------------------------------------------------ the backend dies around a send

    @ParameterizedTest
    @EnumSource(value = Fault.class, names = {"DROP_BEFORE", "DROP_AFTER"})
    void transactionPostLostBeforeOrAfterTheBackendStoredItIsDeliveredOnce(Fault fault) {
        BusCardClient card = issued("BC01", Category.NORMAL, 100_000);
        proxy.failAt(1, fault, "POST /api/transactions");
        TapResult tap = flat(card, 0);
        assertTrue(proxy.faultFired());
        assertTrue(tap.accepted(), "the passenger boards; the chip has been charged");
        assertEquals(Status.QUEUED, tap.outcome().status());
        assertEquals(1, app.queue.size());

        assertEquals(new TransactionService.SyncReport(1, 0, 0), app.transactions.syncAll());
        assertEquals(0, app.queue.rejected().size(), "a resend after a lost answer is not a conflict");
        assertFalse(server.blacklist.containsKey("BC01"));
        assertLedger("BC01", info());
    }

    @Test
    void backendDiesBetweenCardLookupAndSendThenComesBack() {
        BusCardClient card = issued("BC01", Category.NORMAL, 100_000);
        proxy.failAt(1, Fault.DROP_BEFORE, "POST /api/transactions");
        TapResult first = flat(card, 0);
        assertTrue(first.online(), "the card was verified online");
        assertEquals(Status.QUEUED, first.outcome().status());
        proxy.setDown(true);
        TapResult offline = flat(card, 1);
        assertTrue(offline.accepted(), offline.message());
        assertFalse(offline.online());
        proxy.setDown(false);
        TapResult back = flat(card, 2);
        assertEquals(Status.ACCEPTED, back.outcome().status(), back.notes().toString());
        assertEquals(0, app.queue.size());
        assertDeliveredInOrder("BC01");
        assertLedger("BC01", info());
    }

    @Test
    void sessionExpiresWhileOfflineAndQueueWaitsForTheNextLogin() {
        BusCardClient card = issued("BC01", Category.NORMAL, 100_000);
        proxy.setDown(true);
        flat(card, 0);
        flat(card, 1);
        server.expireTokens();
        proxy.setDown(false);
        assertEquals(0, app.sync.runOnce().accepted());
        assertEquals(2, app.queue.size());
        assertEquals(0, app.queue.rejected().size());
        login("terminal");
        assertEquals(2, app.sync.runOnce().accepted());
        assertLedger("BC01", info());
    }

    // ------------------------------------------------------------------ restart and several cards

    @Test
    void restartWithANonEmptyQueueDeliversEverythingInOrder() {
        issued("BC01", Category.NORMAL, 100_000);
        issued("BC02", Category.STUDENT, 100_000);
        proxy.setDown(true);
        app.slots.insertSavedSimulatedCard("BC01");
        flat(app.slots.getClient(), 0);
        app.slots.insertSavedSimulatedCard("BC02");
        flat(app.slots.getClient(), 1);
        app.slots.insertSavedSimulatedCard("BC01");
        flat(app.slots.getClient(), 2);
        assertEquals(3, app.queue.size());

        app.close(); // the machine is switched off
        AppContext restarted = new AppContext(proxy.url(), dir);
        try {
            assertEquals(3, restarted.queue.size());
            restarted.slots.insertSavedSimulatedCard("BC02");
            TapResult offline = restarted.terminal.tapIn(restarted.slots.getClient(), route(1), station(1, 0),
                    AT.plusMinutes(3));
            assertTrue(offline.accepted(), "cached card data survives the restart: " + offline.message());
            proxy.setDown(false);
            restarted.backend.login("terminal", "terminal123");
            restarted.sync.runOnce();
            assertEquals(0, restarted.queue.size());
            assertDeliveredInOrder("BC01");
            assertDeliveredInOrder("BC02");
            restarted.slots.insertSavedSimulatedCard("BC01");
            assertLedger("BC01", restarted.slots.getClient().getInfo());
            restarted.slots.insertSavedSimulatedCard("BC02");
            assertLedger("BC02", restarted.slots.getClient().getInfo());
        } finally {
            restarted.close();
        }
    }

    @Test
    void manyCardsInterleavedOfflineAreAllDeliveredPerCardInOrder() {
        String[] ids = {"BC01", "BC02", "BC03"};
        for (String id : ids) {
            issued(id, Category.NORMAL, 200_000);
        }
        proxy.setDown(true);
        String[] pattern = {"BC01", "BC02", "BC01", "BC03", "BC02", "BC01", "BC03", "BC03", "BC02", "BC01"};
        int minute = 0;
        for (String id : pattern) {
            app.slots.insertSavedSimulatedCard(id);
            assertTrue(flat(app.slots.getClient(), minute++).accepted());
        }
        assertEquals(pattern.length, app.queue.size());
        proxy.setDown(false);
        assertEquals(pattern.length, app.transactions.syncAll().accepted());
        for (String id : ids) {
            assertDeliveredInOrder(id);
            app.slots.insertSavedSimulatedCard(id);
            assertLedger(id, info());
        }
    }

    @Test
    void oneCardsUndeliverableRecordDoesNotBlockTheOtherCards() {
        issued("BC01", Category.NORMAL, 100_000);
        issued("BC02", Category.NORMAL, 100_000);
        proxy.setDown(true);
        app.slots.insertSavedSimulatedCard("BC01");
        flat(app.slots.getClient(), 0);
        app.slots.insertSavedSimulatedCard("BC02");
        flat(app.slots.getClient(), 1);
        proxy.setDown(false);
        // The backend keeps failing (500) on BC01's record; BC02's record is fine.
        for (int i = 0; i < 3; i++) {
            server.failNext("POST /api/transactions", 500);
            app.transactions.syncAll();
        }
        assertTrue(server.accepted.containsKey("BC02#2"),
                "a record the backend cannot take for one card must not hold back every other card");
    }

    // ------------------------------------------------------------------ a record lost before it was queued

    @Test
    void recordLostByACrashIsRecoveredEvenIfTheNextTapIsOffline() {
        BusCardClient card = issued("BC01", Category.NORMAL, 100_000);
        proxy.setDown(true);
        // The chip executed this tap, then the app died before the record reached the queue.
        card.tapIn(1, 101, AT, 7_000, 0, RouteMode.FLAT);
        TapResult next = flat(card, 5);
        assertTrue(next.accepted());
        proxy.setDown(false);
        app.sync.runOnce();
        flat(card, 10); // and the bus is online again
        assertLedger("BC01", info());
    }

    // ------------------------------------------------------------------ slow or hanging backend

    @Test
    void slowBackendStillGivesAnOnlineAnswer() {
        BusCardClient card = issued("BC01", Category.NORMAL, 100_000);
        proxy.delay("GET /api/cards", 1_500);
        TapResult tap = flat(card, 0);
        assertTrue(tap.accepted());
        assertTrue(tap.online());
        assertEquals(Status.ACCEPTED, tap.outcome().status());
    }

    @Test
    void hangingBackendFallsBackToOfflineWithinTheRequestTimeout() {
        BusCardClient card = issued("BC01", Category.NORMAL, 100_000);
        proxy.hang();
        TapResult tap = assertTimeoutPreemptively(Duration.ofSeconds(20), () -> flat(card, 0));
        proxy.release();
        assertTrue(tap.accepted(), tap.message());
        assertFalse(tap.online());
        assertEquals(Status.QUEUED, tap.outcome().status());
        app.transactions.syncAll();
        assertLedger("BC01", info());
    }

    // ------------------------------------------------------------------ concurrency

    @Test
    void tappingWhileTheTimerSyncsOverAFlappingLinkLosesAndDuplicatesNothing() throws Exception {
        BusCardClient card = issued("BC01", Category.NORMAL, 500_000);
        AtomicBoolean stop = new AtomicBoolean();
        ExecutorService pool = Executors.newFixedThreadPool(2);
        Future<?> syncer = pool.submit(() -> {
            while (!stop.get()) {
                app.sync.runOnce();
            }
            return null;
        });
        Future<?> flapper = pool.submit(() -> {
            int i = 0;
            while (!stop.get()) {
                i++;
                proxy.setDown(i % 3 == 0);
                if (i % 3 == 1) {
                    proxy.failAt(1, Fault.DROP_AFTER, "POST /api/transactions");
                }
                Thread.sleep(7);
            }
            proxy.setDown(false);
            return null;
        });
        for (int i = 0; i < 30; i++) {
            assertTrue(flat(card, i).accepted());
        }
        stop.set(true);
        syncer.get();
        flapper.get();
        pool.shutdown();
        app.transactions.syncAll();
        assertEquals(0, app.queue.size());
        assertEquals(0, app.queue.rejected().size(), app.queue.rejected().toString());
        assertDeliveredInOrder("BC01");
        assertLedger("BC01", info());
    }

    @Test
    void twoAppCopiesOnOneDataDirectoryKeepEachOthersQueuedRecords() throws Exception {
        OfflineTxQueue q1 = new OfflineTxQueue(dir);
        OfflineTxQueue q2 = new OfflineTxQueue(dir);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        List<Future<?>> jobs = new ArrayList<>();
        for (OfflineTxQueue q : List.of(q1, q2)) {
            String card = q == q1 ? "A" : "B";
            jobs.add(pool.submit(() -> {
                for (int i = 1; i <= 25; i++) {
                    q.enqueue(new PendingTx(card, i, "TAP_IN", 7_000, 1, 101, card + i, "sig", null, null, null,
                            LocalDateTime.of(2026, 12, 1, 8, 0)));
                }
                return null;
            }));
        }
        for (Future<?> f : jobs) {
            f.get();
        }
        pool.shutdown();
        assertEquals(50, new OfflineTxQueue(dir).size());
    }

    // ------------------------------------------------------------------ local storage trouble

    @Test
    void unwritableDataDirectoryDoesNotStopDeliveryOfOtherCards() throws Exception {
        assumeTrue(!"root".equals(System.getProperty("user.name")), "root ignores permissions");
        issued("BC01", Category.NORMAL, 100_000);
        issued("BC02", Category.NORMAL, 100_000);
        issued("BC03", Category.NORMAL, 100_000);
        proxy.setDown(true);
        for (String id : new String[] {"BC01", "BC02", "BC03"}) {
            app.slots.insertSavedSimulatedCard(id);
            flat(app.slots.getClient(), 0);
        }
        app.slots.eject();
        proxy.setDown(false);
        File data = dir.toFile();
        assertTrue(data.setWritable(false));
        try {
            app.sync.runOnce();
            app.sync.runOnce();
        } finally {
            data.setWritable(true);
        }
        for (String id : new String[] {"BC01", "BC02", "BC03"}) {
            assertTrue(server.accepted.containsKey(id + "#2"),
                    "disk full / read-only: " + id + " was never delivered although the backend is up");
        }
    }

    @Test
    void corruptCardCacheMakesAnOfflineTerminalRefuseRatherThanTrust() throws Exception {
        BusCardClient card = issued("BC01", Category.NORMAL, 100_000);
        Files.writeString(dir.resolve("cards_cache.json"), "{\"BC01\": {\"cardId\": tru");
        proxy.setDown(true);
        TapResult tap = flat(card, 0);
        assertFalse(tap.accepted());
        assertEquals(100_000, tap.balance());
        proxy.setDown(false);
        assertTrue(flat(card, 1).accepted(), "online the cache is rebuilt");
        proxy.setDown(true);
        assertTrue(flat(card, 2).accepted(), "and offline works again");
    }

    @Test
    void corruptQueueFileIsKeptAndReportedByTheTimer() throws Exception {
        issued("BC01", Category.NORMAL, 100_000);
        Path queue = dir.resolve("pending_tx_queue.json");
        Files.writeString(queue, "[{\"cardId\":\"BC01\",\"txCounter\":7, garbage");
        BackgroundSync.State s = app.sync.runOnce();
        assertTrue(s.problem() != null && s.problem().contains("corrupt"), String.valueOf(s.problem()));
        Map<String, String> kept = new HashMap<>();
        try (var files = Files.list(dir)) {
            files.filter(f -> f.getFileName().toString().startsWith("pending_tx_queue.json.corrupt-"))
                    .forEach(f -> kept.put(f.toString(), read(f)));
        }
        assertEquals(1, kept.size());
        assertTrue(kept.values().iterator().next().contains("garbage"));
    }

    private static String read(Path f) {
        try {
            return Files.readString(f);
        } catch (java.io.IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }
}
