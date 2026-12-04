package com.buscard.desktop.net;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.buscard.desktop.net.OfflineTxQueue.PendingTx;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class OfflineTxQueueTest {

    @TempDir
    Path dir;

    static PendingTx tx(String card, long counter, String raw) {
        return new PendingTx(card, counter, "TAP_IN", 7_000, 1, 101, raw, "sig", null, null, null,
                LocalDateTime.of(2026, 12, 1, 8, 0));
    }

    @Test
    void survivesRestartAndOrdersByCounter() {
        OfflineTxQueue q = new OfflineTxQueue(dir);
        q.enqueue(tx("A", 3, "a3"));
        q.enqueue(tx("B", 1, "b1"));
        q.enqueue(tx("A", 2, "a2"));
        q.enqueue(tx("A", 2, "a2"));
        OfflineTxQueue again = new OfflineTxQueue(dir);
        assertEquals(3, again.size());
        assertEquals(List.of(2L, 3L), again.pendingFor("A").stream().map(PendingTx::txCounter).toList());
    }

    @Test
    void sameCounterWithOtherContentIsNotDropped() {
        OfflineTxQueue q = new OfflineTxQueue(dir);
        q.enqueue(tx("A", 1, "genuine"));
        q.enqueue(tx("A", 1, "cloned"));
        assertEquals(2, q.size());
    }

    @Test
    void rejectedMovesToPersistentListAndCanBeRetried() {
        OfflineTxQueue q = new OfflineTxQueue(dir);
        q.enqueue(tx("A", 1, "a1"));
        q.rejected(q.pending().get(0), 409, "trùng");
        OfflineTxQueue again = new OfflineTxQueue(dir);
        assertEquals(0, again.size());
        assertEquals("trùng", again.rejected().get(0).reason());
        again.retry(again.rejected().get(0));
        assertEquals(1, again.size());
        assertEquals(0, again.rejected().size());
    }

    @Test
    void corruptFileIsSetAsideNotOverwritten() throws Exception {
        Files.writeString(dir.resolve("pending_tx_queue.json"), "[{\"cardId\":\"A\", broken");
        OfflineTxQueue q = new OfflineTxQueue(dir);
        q.enqueue(tx("B", 1, "b1"));
        assertEquals(1, q.size());
        assertEquals(1, q.warnings().size());
        try (Stream<Path> files = Files.list(dir)) {
            Path kept = files.filter(f -> f.getFileName().toString().contains(".corrupt-")).findFirst().orElseThrow();
            assertTrue(Files.readString(kept).contains("broken"));
        }
    }

    @Test
    void writesAreAtomicAndLeaveNoTempFiles() throws Exception {
        OfflineTxQueue q = new OfflineTxQueue(dir);
        q.enqueue(tx("A", 1, "a1"));
        Path file = dir.resolve("pending_tx_queue.json");
        Object before = Files.getAttribute(file, "unix:ino");
        q.enqueue(tx("A", 2, "a2"));
        // Được thay bằng việc chuyển một file hoàn chỉnh, không bao giờ ghi đè tại chỗ.
        assertTrue(!before.equals(Files.getAttribute(file, "unix:ino")));
        try (Stream<Path> files = Files.list(dir)) {
            assertTrue(files.noneMatch(f -> f.toString().endsWith(".tmp")));
        }
    }

    @Test
    void writeErrorSurfacesAndKeepsTheTransactionInMemory() throws Exception {
        Path blocked = dir.resolve("blocked");
        Files.writeString(blocked, "a file where the directory should be");
        OfflineTxQueue q = new OfflineTxQueue(blocked);
        assertThrows(LocalStorageException.class, () -> q.enqueue(tx("A", 1, "a1")));
        Files.delete(blocked);
        assertEquals(1, q.size());
        q.enqueue(tx("A", 2, "a2"));
        assertEquals(2, new OfflineTxQueue(blocked).size(), "the next successful write persists both");
    }
}
