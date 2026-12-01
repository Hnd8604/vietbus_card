package com.buscard.desktop.service;

import com.buscard.common.BusCardClient;
import com.buscard.common.CardConstants.PassType;
import com.buscard.common.CardConstants.TxType;
import com.buscard.common.CardInfo;
import com.buscard.common.TxRecord;
import com.buscard.desktop.net.AuthRequiredException;
import com.buscard.desktop.net.BackendClient;
import com.buscard.desktop.net.BackendException;
import com.buscard.desktop.net.BackendRejectedException;
import com.buscard.desktop.net.LocalStorageException;
import com.buscard.desktop.net.OfflineTxQueue;
import com.buscard.desktop.net.OfflineTxQueue.PendingTx;
import java.time.LocalDate;
import java.util.LinkedHashSet;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Delivers card-signed transactions. Each one is written to the durable queue before it is sent, and a card's
 * transactions are always sent in counter order.
 */
public class TransactionService {

    public enum Status { ACCEPTED, QUEUED, REJECTED }

    /** The chip has already executed {@code tx}, whatever the status. */
    public record Outcome(Status status, TxRecord tx, String message) {
    }

    public record SyncReport(int accepted, int rejected, int remaining) {
    }

    private record FlushResult(int accepted, int rejected, BackendException stoppedBy) {
    }

    private final BackendClient backend;
    private final OfflineTxQueue queue;
    private final ReentrantLock sendLock = new ReentrantLock();

    public TransactionService(BackendClient backend, OfflineTxQueue queue) {
        this.backend = backend;
        this.queue = queue;
    }

    public OfflineTxQueue queue() {
        return queue;
    }

    /** Delivers a transaction the chip just executed. Pass fields only for BUY_PASS. Never throws for delivery. */
    public Outcome submit(TxRecord tx, PassType passType, Integer passRoute, LocalDate passExpiry,
                          boolean tryOnline) {
        PendingTx pending = PendingTx.of(tx, passType, passRoute, passExpiry);
        String storageError = null;
        try {
            queue.enqueue(pending);
        } catch (LocalStorageException e) {
            storageError = e.getMessage();
        }
        if (!tryOnline) {
            return queued(tx, "Backend không kết nối được", storageError);
        }
        sendLock.lock();
        try {
            FlushResult result = flushCard(tx.cardId());
            if (isPending(pending)) {
                return queued(tx, result.stoppedBy() == null ? "chưa gửi được" : result.stoppedBy().getMessage(),
                        storageError);
            }
            String rejection = rejectionOf(pending);
            return rejection == null
                    ? new Outcome(Status.ACCEPTED, tx, storageError == null ? "Đã đối soát với Backend"
                            : "Backend đã nhận giao dịch, nhưng có lỗi lưu trữ: " + storageError)
                    : new Outcome(Status.REJECTED, tx, chipChanged(tx) + " Backend từ chối giao dịch: " + rejection
                            + ". Giao dịch được giữ trong danh sách bị từ chối, không thực hiện lại trên thẻ.");
        } catch (LocalStorageException e) {
            return queued(tx, "chưa rõ kết quả gửi", e.getMessage());
        } finally {
            sendLock.unlock();
        }
    }

    public Outcome submit(TxRecord tx, boolean tryOnline) {
        return submit(tx, null, null, null, tryOnline);
    }

    /** Sends everything pending, card by card. */
    public SyncReport syncAll() {
        int accepted = 0;
        int rejected = 0;
        LinkedHashSet<String> cards = new LinkedHashSet<>();
        queue.pending().forEach(p -> cards.add(p.cardId()));
        for (String cardId : cards) {
            sendLock.lock();
            try {
                FlushResult r = flushCard(cardId);
                accepted += r.accepted();
                rejected += r.rejected();
                if (r.stoppedBy() != null) {
                    break;
                }
            } finally {
                sendLock.unlock();
            }
        }
        return new SyncReport(accepted, rejected, queue.size());
    }

    /**
     * Re-reads the last record from the chip when the backend is behind (e.g. the app died between the chip update
     * and the delivery).
     */
    public void recoverLast(BusCardClient client, CardInfo info, long backendCounter) {
        if (info.txCounter() <= backendCounter) {
            return;
        }
        TxRecord last = client.getLastTx();
        PendingTx pending = PendingTx.of(last, null, null, null);
        if (rejectionOf(pending) != null) {
            return;
        }
        if (last.type() == TxType.BUY_PASS) {
            submit(last, info.passType(), info.passRoute(), info.passExpiry(), true);
        } else {
            submit(last, true);
        }
    }

    private FlushResult flushCard(String cardId) {
        int accepted = 0;
        int rejected = 0;
        for (PendingTx tx : queue.pendingFor(cardId)) {
            try {
                backend.postTransaction(tx.cardId(), tx.txCounter(), tx.rawBase64(), tx.signatureBase64(),
                        tx.passType(), tx.passRoute(), tx.passExpiry());
                queue.accepted(tx);
                accepted++;
            } catch (AuthRequiredException e) {
                return new FlushResult(accepted, rejected, e);
            } catch (BackendRejectedException e) {
                queue.rejected(tx, e.status(), e.getMessage());
                rejected++;
            } catch (BackendException e) {
                return new FlushResult(accepted, rejected, e);
            }
        }
        return new FlushResult(accepted, rejected, null);
    }

    private boolean isPending(PendingTx tx) {
        return queue.pending().stream().anyMatch(p -> p.rawBase64().equals(tx.rawBase64()));
    }

    private String rejectionOf(PendingTx tx) {
        return queue.rejected().stream().filter(r -> r.tx().rawBase64().equals(tx.rawBase64()))
                .map(OfflineTxQueue.RejectedTx::reason).findFirst().orElse(null);
    }

    private static Outcome queued(TxRecord tx, String why, String storageError) {
        if (storageError != null) {
            return new Outcome(Status.QUEUED, tx, chipChanged(tx) + " Chưa gửi được (" + why
                    + ") và KHÔNG ghi được hàng đợi xuống đĩa: " + storageError
                    + ". Không tắt ứng dụng trước khi đồng bộ xong!");
        }
        return new Outcome(Status.QUEUED, tx, chipChanged(tx) + " Giao dịch nằm trong hàng đợi (" + why
                + ") và sẽ tự đồng bộ.");
    }

    private static String chipChanged(TxRecord tx) {
        return "Thẻ ĐÃ ghi nhận giao dịch trên chip (số dư " + Money.format(tx.balanceAfter()) + ").";
    }
}
