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
import com.buscard.desktop.net.LocalCache;
import com.buscard.desktop.net.LocalStorageException;
import com.buscard.desktop.net.ServerErrorException;
import com.buscard.desktop.net.OfflineTxQueue;
import com.buscard.desktop.net.OfflineTxQueue.PendingTx;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Gửi các giao dịch có chữ ký thẻ. Mỗi giao dịch được ghi vào hàng đợi lưu bền trước khi gửi, và các giao dịch
 * của một thẻ luôn được gửi theo thứ tự bộ đếm.
 */
public class TransactionService {

    public enum Status { ACCEPTED, QUEUED, REJECTED }

    /** Chip đã thực hiện {@code tx}, bất kể trạng thái. */
    public record Outcome(Status status, TxRecord tx, String message) {
    }

    public record SyncReport(int accepted, int rejected, int remaining) {
    }

    /** {@code stoppedBy}: lý do các bản ghi còn lại của thẻ không được gửi; {@code storageError}: lần ghi thất bại. */
    private record FlushResult(Set<String> acceptedRaw, Map<String, String> rejectedRaw, BackendException stoppedBy,
                               String storageError) {
    }

    private final BackendClient backend;
    private final OfflineTxQueue queue;
    private final LocalCache cache;
    private final ReentrantLock sendLock = new ReentrantLock();

    public TransactionService(BackendClient backend, OfflineTxQueue queue, LocalCache cache) {
        this.backend = backend;
        this.queue = queue;
        this.cache = cache;
    }

    public OfflineTxQueue queue() {
        return queue;
    }

    /** Gửi một giao dịch chip vừa thực hiện. Chỉ truyền các trường vé tháng với BUY_PASS. Không bao giờ ném lỗi vì việc gửi. */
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
            FlushResult result = flushCard(tx.cardId(), storageError == null ? null : pending);
            if (result.acceptedRaw().contains(pending.rawBase64())) {
                String problem = storageError != null ? storageError : result.storageError();
                return new Outcome(Status.ACCEPTED, tx, problem == null ? "Đã đối soát với Backend"
                        : "Backend đã nhận giao dịch, nhưng có lỗi lưu trữ: " + problem);
            }
            String rejection = result.rejectedRaw().get(pending.rawBase64());
            if (rejection == null) {
                rejection = rejectionOf(pending);
            }
            if (rejection != null) {
                return new Outcome(Status.REJECTED, tx, chipChanged(tx) + " Backend từ chối giao dịch: " + rejection
                        + ". Giao dịch được giữ trong danh sách bị từ chối, không thực hiện lại trên thẻ.");
            }
            return queued(tx, result.stoppedBy() == null ? "chưa gửi được" : result.stoppedBy().getMessage(),
                    storageError != null ? storageError : result.storageError());
        } catch (LocalStorageException e) {
            return queued(tx, "chưa rõ kết quả gửi", e.getMessage());
        } finally {
            sendLock.unlock();
        }
    }

    public Outcome submit(TxRecord tx, boolean tryOnline) {
        return submit(tx, null, null, null, tryOnline);
    }

    /**
     * Gửi mọi thứ đang chờ, từng thẻ một. Thẻ có bản ghi bị backend lỗi (5xx) không giữ chân các thẻ
     * khác; chỉ mất kết nối hoặc mất phiên mới dừng lượt gửi.
     */
    public SyncReport syncAll() {
        int accepted = 0;
        int rejected = 0;
        LinkedHashSet<String> cards = new LinkedHashSet<>();
        queue.pending().forEach(p -> cards.add(p.cardId()));
        for (String cardId : cards) {
            sendLock.lock();
            try {
                FlushResult r = flushCard(cardId, null);
                accepted += r.acceptedRaw().size();
                rejected += r.rejectedRaw().size();
                if (r.stoppedBy() != null && !(r.stoppedBy() instanceof ServerErrorException)) {
                    break;
                }
            } finally {
                sendLock.unlock();
            }
        }
        int remaining;
        try {
            remaining = queue.size();
        } catch (LocalStorageException e) {
            remaining = -1;
        }
        return new SyncReport(accepted, rejected, remaining);
    }

    /**
     * Đọc lại bản ghi gần nhất từ chip khi backend đang tụt sau (ví dụ ứng dụng chết giữa lúc cập nhật chip
     * và lúc gửi).
     */
    public void recoverLast(BusCardClient client, CardInfo info, long backendCounter, boolean online) {
        if (info.txCounter() <= backendCounter
                || queue.pendingFor(info.cardId()).stream().anyMatch(p -> p.txCounter() >= info.txCounter())) {
            return;
        }
        TxRecord last = client.getLastTx();
        if (last == null || last.counter() != info.txCounter() || !last.cardId().equals(info.cardId())) {
            return;
        }
        PendingTx pending = PendingTx.of(last, null, null, null);
        if (rejectionOf(pending) != null) {
            return;
        }
        if (last.type() == TxType.BUY_PASS) {
            submit(last, info.passType(), info.passRoute(), info.passExpiry(), online);
        } else {
            submit(last, online);
        }
    }

    public void recoverLast(BusCardClient client, CardInfo info, long backendCounter) {
        recoverLast(client, info, backendCounter, true);
    }

    /** {@code extra}: bản ghi để gửi thay thế kể cả khi hàng đợi không lưu được nó. */
    private FlushResult flushCard(String cardId, PendingTx extra) {
        Set<String> accepted = new HashSet<>();
        Map<String, String> rejected = new HashMap<>();
        String storageError = null;
        List<PendingTx> todo = new ArrayList<>();
        try {
            todo.addAll(queue.pendingFor(cardId));
        } catch (LocalStorageException e) {
            storageError = e.getMessage();
        }
        if (extra != null && todo.stream().noneMatch(p -> p.rawBase64().equals(extra.rawBase64()))) {
            todo.add(extra);
            todo.sort(Comparator.comparingLong(PendingTx::txCounter));
        }
        for (PendingTx tx : todo) {
            try {
                backend.postTransaction(tx.cardId(), tx.txCounter(), tx.rawBase64(), tx.signatureBase64(),
                        tx.passType(), tx.passRoute(), tx.passExpiry());
                accepted.add(tx.rawBase64());
                delivered(tx);
                queue.accepted(tx);
            } catch (AuthRequiredException e) {
                return new FlushResult(accepted, rejected, e, storageError);
            } catch (BackendRejectedException e) {
                rejected.put(tx.rawBase64(), e.getMessage());
                try {
                    queue.rejected(tx, e.status(), e.getMessage());
                } catch (LocalStorageException storage) {
                    // Vẫn còn chờ trên đĩa: nó sẽ được gửi và bị từ chối lại sau, không bao giờ mất.
                    storageError = report(storage);
                }
            } catch (BackendException e) {
                return new FlushResult(accepted, rejected, e, storageError);
            } catch (LocalStorageException e) {
                // Đã được chấp nhận, nhưng không cập nhật được file hàng đợi: lần gửi lại sau sẽ được trả lời là bản trùng.
                storageError = report(e);
            }
        }
        return new FlushResult(accepted, rejected, null, storageError);
    }

    private String report(LocalStorageException e) {
        queue.warn(e.getMessage());
        return e.getMessage();
    }

    /** Giữ bản sao ngoại tuyến của bộ đếm đã gửi gần nhất của thẻ luôn cập nhật. */
    private void delivered(PendingTx tx) {
        if (cache == null) {
            return;
        }
        try {
            cache.delivered(tx.cardId(), tx.txCounter());
        } catch (LocalStorageException e) {
            cache.warn(e.getMessage());
        }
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
