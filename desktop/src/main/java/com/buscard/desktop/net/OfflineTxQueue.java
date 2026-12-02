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
 * Durable store of card-signed transactions the backend has not accepted yet. A transaction leaves the pending list
 * only when it was accepted, or moves to the rejected list; nothing is ever deleted otherwise.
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

        /** Same card record. Two records sharing a counter but not their content are both kept (cloned card). */
        boolean sameRecord(PendingTx other) {
            return rawBase64.equals(other.rawBase64);
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record RejectedTx(PendingTx tx, int status, String reason, LocalDateTime rejectedAt) {
    }

    private final JsonFile<List<PendingTx>> pendingFile;
    private final JsonFile<List<RejectedTx>> rejectedFile;
    /** Transactions whose write to disk failed; retried with every later write. */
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

    /** Problems the operator must know about (e.g. a corrupt file that was set aside). */
    public List<String> warnings() {
        return List.copyOf(warnings);
    }

    /** Records a storage problem the operator has to see. */
    public void warn(String message) {
        warnings.add(message);
    }

    /** @throws LocalStorageException if it is only held in memory; it is still part of {@link #pending()}. */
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

    /** Pending transactions of one card in counter order. */
    public List<PendingTx> pendingFor(String cardId) {
        return pending().stream().filter(t -> t.cardId().equals(cardId))
                .sorted(Comparator.comparingLong(PendingTx::txCounter)).toList();
    }

    public int size() {
        return pending().size();
    }

    /** The backend accepted {@code tx}. */
    public synchronized void accepted(PendingTx tx) {
        unsaved.removeIf(tx::sameRecord);
        writePending(tx);
        changed();
    }

    /** The backend refused {@code tx}: keep it, visibly, in the rejected list. */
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

    /** Puts a rejected transaction back into the pending list (e.g. after the card has been registered). */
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
