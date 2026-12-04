package com.buscard.desktop.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.buscard.common.BusCardClient;
import com.buscard.common.CardConstants.Category;
import com.buscard.common.CardConstants.RouteMode;
import com.buscard.common.TxRecord;
import com.buscard.desktop.net.OfflineTxQueue;
import com.buscard.desktop.service.TerminalService.TapResult;
import com.buscard.desktop.service.TransactionService.Outcome;
import com.buscard.desktop.service.TransactionService.Status;
import com.buscard.desktop.service.TransactionService.SyncReport;
import com.buscard.desktop.support.DesktopTest;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class TransactionServiceTest extends DesktopTest {

    private TxRecord chipTap(BusCardClient card) {
        return card.tapIn(1, 101, NOW, 7_000, 0, RouteMode.FLAT);
    }

    private List<Long> receivedCounters() {
        return server.received.stream().map(TxRecord::counter).toList();
    }

    @Test
    void offlineTransactionsAreSentBeforeANewOneInCounterOrder() {
        BusCardClient card = issued("BC01", Category.NORMAL, 100_000);
        server.received.clear();
        server.setDown(true);
        assertEquals(Status.QUEUED, app.transactions.submit(chipTap(card), true).status());
        assertEquals(Status.QUEUED, app.transactions.submit(chipTap(card), false).status());
        server.setDown(false);
        assertEquals(Status.ACCEPTED, app.transactions.submit(chipTap(card), true).status());
        assertEquals(List.of(2L, 3L, 4L), receivedCounters());
        assertEquals(0, app.queue.size());
    }

    @Test
    void timerSyncsWithoutOperator() throws Exception {
        BusCardClient card = issued("BC01", Category.NORMAL, 100_000);
        server.setDown(true);
        app.transactions.submit(chipTap(card), true);
        app.transactions.submit(chipTap(card), true);
        server.received.clear();
        server.setDown(false);
        CountDownLatch synced = new CountDownLatch(1);
        app.sync.setListener(s -> {
            if (s.pending() == 0 && s.accepted() == 2) {
                synced.countDown();
            }
        });
        app.sync.start(50);
        assertTrue(synced.await(10, TimeUnit.SECONDS));
        assertEquals(List.of(2L, 3L), receivedCounters());
    }

    @Test
    void conflictIsNotTreatedAsSyncedAndOthersStillGo() {
        BusCardClient card = issued("BC01", Category.NORMAL, 100_000);
        app.transactions.submit(chipTap(card), false);
        app.transactions.submit(chipTap(card), false);
        server.failNext("POST /api/transactions", 409);
        SyncReport report = app.transactions.syncAll();
        assertEquals(new SyncReport(1, 1, 0), report);
        OfflineTxQueue restarted = new OfflineTxQueue(dir);
        assertEquals(1, restarted.rejected().size());
        assertEquals(409, restarted.rejected().get(0).status());
        assertEquals(2, restarted.rejected().get(0).tx().txCounter());
        // Thử lại sau khi nguyên nhân đã được khắc phục.
        app.queue.retry(app.queue.rejected().get(0));
        assertEquals(new SyncReport(1, 0, 0), app.transactions.syncAll());
        assertTrue(server.accepted.containsKey("BC01#2"));
    }

    @Test
    void expiredLoginKeepsTransactionsUntilLoggedInAgain() {
        BusCardClient card = issued("BC01", Category.NORMAL, 100_000);
        server.expireTokens();
        Outcome outcome = app.transactions.submit(chipTap(card), true);
        assertEquals(Status.QUEUED, outcome.status());
        assertEquals(1, app.queue.size());
        assertEquals(0, app.transactions.syncAll().accepted());
        assertEquals(1, app.queue.size());
        assertEquals(0, app.queue.rejected().size());
        login("admin");
        assertEquals(1, app.transactions.syncAll().accepted());
        assertEquals(0, app.queue.size());
    }

    @ParameterizedTest
    @ValueSource(ints = {408, 429, 500, 501, 502, 503, 504, 302})
    void temporaryErrorsNeverRejectQueuedTransactions(int status) {
        BusCardClient card = issued("BC01", Category.NORMAL, 100_000);
        server.failNext("POST /api/transactions", status);
        assertEquals(Status.QUEUED, app.transactions.submit(chipTap(card), true).status());
        server.failNext("POST /api/transactions", status);
        assertEquals(new SyncReport(0, 0, 1), app.transactions.syncAll());
        assertEquals(0, app.queue.rejected().size());
        assertEquals(new SyncReport(1, 0, 0), app.transactions.syncAll());
        assertTrue(server.accepted.containsKey("BC01#2"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"<html>Wi-Fi login</html>", "", "{}",
        "{\"cardId\":\"BC01\",\"txCounter\":1}"})
    void answerThatDoesNotConfirmTheRecordDoesNotDropIt(String body) {
        BusCardClient card = issued("BC01", Category.NORMAL, 100_000);
        server.intercept = body;
        assertEquals(Status.QUEUED, app.transactions.submit(chipTap(card), true).status());
        assertEquals(1, app.queue.size());
        assertEquals(1, app.transactions.syncAll().accepted());
    }

    @Test
    void rejectionAfterChipChangeTellsTheOperator() {
        BusCardClient card = issued("BC01", Category.NORMAL, 100_000);
        server.failNext("POST /api/transactions", 403);
        Outcome outcome = app.transactions.submit(chipTap(card), true);
        assertEquals(Status.REJECTED, outcome.status());
        assertTrue(outcome.message().contains("Thẻ ĐÃ ghi nhận giao dịch"), outcome.message());
        assertTrue(outcome.message().contains("93.000 đ"), outcome.message());
        assertEquals(1, app.queue.rejected().size());
    }

    @Test
    void unsavedQueueIsReportedToTheOperator() throws Exception {
        BusCardClient card = issued("BC01", Category.NORMAL, 100_000);
        server.setDown(true);
        // Không thay được file hàng đợi: một thư mục không rỗng nằm ở vị trí đó.
        java.nio.file.Files.deleteIfExists(dir.resolve("pending_tx_queue.json"));
        java.nio.file.Files.createDirectories(dir.resolve("pending_tx_queue.json/x"));
        Outcome outcome = app.transactions.submit(chipTap(card), true);
        assertEquals(Status.QUEUED, outcome.status());
        assertTrue(outcome.message().contains("KHÔNG ghi được hàng đợi"), outcome.message());
        java.nio.file.Files.delete(dir.resolve("pending_tx_queue.json/x"));
        java.nio.file.Files.delete(dir.resolve("pending_tx_queue.json"));
        server.setDown(false);
        assertEquals(1, app.transactions.syncAll().accepted());
    }

    @Test
    void recordLostBeforeDeliveryIsRecoveredFromTheChip() {
        BusCardClient card = issued("BC01", Category.NORMAL, 100_000);
        chipTap(card); // ứng dụng "chết" trước khi gửi bản ghi này
        TapResult next = app.terminal.tapIn(card, route(1), station(1, 0), NOW);
        assertTrue(next.accepted());
        assertTrue(server.accepted.containsKey("BC01#2"));
        assertTrue(server.accepted.containsKey("BC01#3"));
    }
}
