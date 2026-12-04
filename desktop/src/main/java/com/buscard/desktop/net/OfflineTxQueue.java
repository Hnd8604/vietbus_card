package com.buscard.desktop.net;

import com.buscard.common.CardConstants.PassType;
import com.buscard.common.TxRecord;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CopyOnWriteArraySet;

/**
 * Kho lưu bền các giao dịch có chữ ký thẻ mà backend chưa chấp nhận. Giao dịch chỉ rời danh sách chờ
 * khi đã được chấp nhận, hoặc chuyển sang danh sách bị từ chối; ngoài ra không bao giờ xóa gì.
 */
public class OfflineTxQueue {

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record PendingTx(String cardId, long txCounter, String txType, long amount, int routeId, int stationId,
                            String rawBase64, String signatureBase64, PassType passType, Integer passRoute,
                            LocalDate passExpiry, LocalDateTime queuedAt) {

        public static PendingTx of(TxRecord tx, PassType passType, Integer passRoute, LocalDate passExpiry) {
            Base64.Encoder b64 = Base64.getEncoder();
            return new PendingTx(tx.cardId(), tx.counter(), tx.type().name(), tx.amount(), tx.route(), tx.station(),
                    b64.encodeToString(tx.raw()), b64.encodeToString(tx.signature()), passType, passRoute, passExpiry,
                    LocalDateTime.now());
        }

        /** Cùng một bản ghi thẻ. Hai bản ghi chung bộ đếm nhưng khác nội dung đều được giữ (thẻ sao chép). */
        boolean sameRecord(PendingTx other) {
            return rawBase64.equals(other.rawBase64);
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record RejectedTx(PendingTx tx, int status, String reason, LocalDateTime rejectedAt) {
    }

    private final JsonFile<List<PendingTx>> pendingFile;
    private final JsonFile<List<RejectedTx>> rejectedFile;
    /** Các giao dịch ghi xuống đĩa thất bại; được thử lại ở mỗi lần ghi sau. */
    private final List<PendingTx> unsaved = new ArrayList<>();
    private final List<Runnable> listeners = new CopyOnWriteArrayList<>();
    private final Set<String> warnings = new CopyOnWriteArraySet<>();

    public OfflineTxQueue(Path dir) {
        pendingFile = new JsonFile<>(dir.resolve("pending_tx_queue.json"),
                t -> t.constructCollectionType(List.class, PendingTx.class), List::of, warnings::add);
        rejectedFile = new JsonFile<>(dir.resolve("rejected_tx.json"),
                t -> t.constructCollectionType(List.class, RejectedTx.class), List::of, warnings::add);
    }

    public void addListener(Runnable listener) {
        listeners.add(listener);
    }

    /** Các vấn đề người vận hành phải biết (ví dụ một file hỏng đã được để sang một bên). */
    public List<String> warnings() {
        return List.copyOf(warnings);
    }

    /** Ghi nhận một vấn đề lưu trữ mà người vận hành phải thấy. */
    public void warn(String message) {
        warnings.add(message);
    }

    /** @throws LocalStorageException nếu nó chỉ được giữ trong bộ nhớ; nó vẫn là một phần của {@link #pending()}. */
    public synchronized void enqueue(PendingTx tx) {
        if (unsaved.stream().noneMatch(tx::sameRecord)) {
            unsaved.add(tx);
        }
        try {
            writePending(null);
        } finally {
            changed();
        }
    }

    public synchronized List<PendingTx> pending() {
        List<PendingTx> all = new ArrayList<>(pendingFile.read());
        for (PendingTx tx : unsaved) {
            if (all.stream().noneMatch(tx::sameRecord)) {
                all.add(tx);
            }
        }
        return all;
    }

    /** Các giao dịch chờ của một thẻ theo thứ tự bộ đếm. */
    public List<PendingTx> pendingFor(String cardId) {
        return pending().stream().filter(t -> t.cardId().equals(cardId))
                .sorted(Comparator.comparingLong(PendingTx::txCounter)).toList();
    }

    public int size() {
        return pending().size();
    }

    /** Backend đã chấp nhận {@code tx}. */
    public synchronized void accepted(PendingTx tx) {
        unsaved.removeIf(tx::sameRecord);
        writePending(tx);
        changed();
    }

    /** Backend đã từ chối {@code tx}: giữ nó, một cách nhìn thấy được, trong danh sách bị từ chối. */
    public synchronized void rejected(PendingTx tx, int status, String reason) {
        rejectedFile.update(list -> {
            List<RejectedTx> out = new ArrayList<>(list);
            out.removeIf(r -> r.tx().sameRecord(tx));
            out.add(new RejectedTx(tx, status, reason, LocalDateTime.now()));
            return out;
        });
        unsaved.removeIf(tx::sameRecord);
        writePending(tx);
        changed();
    }

    public List<RejectedTx> rejected() {
        return rejectedFile.read();
    }

    /** Đưa một giao dịch bị từ chối trở lại danh sách chờ (ví dụ sau khi thẻ đã được đăng ký). */
    public synchronized void retry(RejectedTx rejected) {
        enqueue(rejected.tx());
        rejectedFile.update(list -> {
            List<RejectedTx> out = new ArrayList<>(list);
            out.removeIf(r -> r.tx().sameRecord(rejected.tx()));
            return out;
        });
        changed();
    }

    private void writePending(PendingTx removed) {
        pendingFile.update(list -> {
            List<PendingTx> out = new ArrayList<>(list);
            if (removed != null) {
                out.removeIf(removed::sameRecord);
            }
            for (PendingTx tx : unsaved) {
                if (out.stream().noneMatch(tx::sameRecord)) {
                    out.add(tx);
                }
            }
            return out;
        });
        unsaved.clear();
    }

    private void changed() {
        listeners.forEach(Runnable::run);
    }
}
