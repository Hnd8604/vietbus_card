package com.buscard.desktop.service;

import com.buscard.desktop.net.OfflineTxQueue;

import com.buscard.common.BusCardClient;
import com.buscard.common.CardConstants;
import com.buscard.common.CardConstants.CardState;
import com.buscard.common.CardInfo;
import com.buscard.common.CardStatusException;
import com.buscard.desktop.net.Api.Login;
import com.buscard.desktop.net.Api.Role;
import com.buscard.desktop.net.BackendException;
import com.buscard.common.RsaKeys;
import com.buscard.desktop.net.Api.Card;
import com.buscard.desktop.net.AuthRequiredException;
import com.buscard.desktop.net.BackendClient;
import com.buscard.desktop.net.BackendUnavailableException;
import com.buscard.desktop.net.LocalCache;
import com.buscard.desktop.net.LocalStorageException;
import java.security.PublicKey;
import java.util.Arrays;

/**
 * Decides whether the inserted card is the genuine, usable card the backend registered: registered key + RSA
 * challenge, blacklist, administrative status. Offline it relies on data cached earlier and refuses unknown cards.
 */
public class CardVerifier {

    public enum Verdict { OK, UNKNOWN, UNKNOWN_OFFLINE, CLONE, ROLLBACK, BLACKLISTED, BLOCKED, EXPIRED, NO_BLACKLIST }

    /** {@code card} is null for unknown cards. {@code online} tells whether the backend answered. */
    public record Check(Verdict verdict, boolean online, Card card, String message) {

        public boolean ok() {
            return verdict == Verdict.OK;
        }

        /** The card proved it holds the registered key. */
        public boolean genuine() {
            return verdict != Verdict.UNKNOWN && verdict != Verdict.UNKNOWN_OFFLINE && verdict != Verdict.CLONE
                    && verdict != Verdict.ROLLBACK;
        }
    }

    private final BackendClient backend;
    private final LocalCache cache;
    private final BlacklistService blacklist;
    private final OfflineTxQueue queue;

    public CardVerifier(BackendClient backend, LocalCache cache, BlacklistService blacklist) {
        this(backend, cache, blacklist, null);
    }

    /** {@code queue}: records this terminal holds but has not delivered yet also count as seen counters. */
    public CardVerifier(BackendClient backend, LocalCache cache, BlacklistService blacklist, OfflineTxQueue queue) {
        this.queue = queue;
        this.backend = backend;
        this.cache = cache;
        this.blacklist = blacklist;
    }

    public Check check(BusCardClient client, CardInfo info) {
        String cardId = info.cardId();
        boolean online;
        Card card;
        try {
            card = backend.card(cardId);
            online = true;
            if (card != null) {
                remember(card);
            }
        } catch (BackendUnavailableException | AuthRequiredException e) {
            online = false;
            card = cache.card(cardId);
        }
        if (card == null) {
            return online
                    ? new Check(Verdict.UNKNOWN, true, null, "Thẻ " + cardId + " chưa được đăng ký trên hệ thống")
                    : new Check(Verdict.UNKNOWN_OFFLINE, false, null, "Đang ngoại tuyến và máy chưa từng xác minh thẻ "
                            + cardId + ", không thể chấp nhận");
        }
        PublicKey registered = RsaKeys.fromBase64(card.publicKeyX509());
        // The key the card presents is never trusted, only compared; the challenge proves possession.
        if (!Arrays.equals(registered.getEncoded(), client.getPublicKey().getEncoded())
                || !client.authenticate(registered, info)) {
            return new Check(Verdict.CLONE, online, card,
                    "Phát hiện thẻ giả mạo hoặc sao chép: chữ ký RSA không khớp khóa đã đăng ký");
        }
        // A copy of a card image holds the genuine key; its counter, signed in the challenge, gives it away.
        // Offline, the last counter this terminal knows the backend holds (cached at each lookup and each delivered
        // record) stands in for the backend: a genuine card's counter only grows, whatever other terminals did.
        // Records still queued here count too: a copy presented after this terminal saw the original move on is refused.
        long known = card.lastTxCounter();
        if (queue != null) {
            for (OfflineTxQueue.PendingTx tx : queue.pendingFor(cardId)) {
                known = Math.max(known, tx.txCounter());
            }
        }
        if (info.txCounter() < known) {
            return new Check(Verdict.ROLLBACK, online, card, "Phát hiện thẻ sao chép hoặc bị quay lui dữ liệu: bộ đếm "
                    + "giao dịch trên chip (" + info.txCounter() + ") nhỏ hơn " + (online ? "Backend" : "máy này đã thấy")
                    + " (" + known + ")");
        }
        if (online ? card.blacklisted() : blacklist.contains(cardId)) {
            return new Check(Verdict.BLACKLISTED, online, card, "Thẻ nằm trong danh sách đen");
        }
        if (!online && !blacklist.isAvailable()) {
            return new Check(Verdict.NO_BLACKLIST, false, card,
                    "Đang ngoại tuyến và máy chưa từng tải danh sách đen, không thể chấp nhận thẻ");
        }
        String status = card.status() == null ? "" : card.status();
        return switch (status) {
            case "ACTIVE" -> new Check(Verdict.OK, online, card, "Xác thực RSA hợp lệ"
                    + (online ? " (Backend)" : " (dữ liệu ngoại tuyến)"));
            case "EXPIRED" -> new Check(Verdict.EXPIRED, online, card, "Thẻ đã hết hạn");
            default -> new Check(Verdict.BLOCKED, online, card, "Thẻ không được phép sử dụng: " + Labels.code(status)
                    + (card.statusReason() == null || card.statusReason().isBlank() ? ""
                            : " (" + card.statusReason() + ")"));
        };
    }

    /** Verifies the PIN; when that blocks the card, the backend is told right away. */
    public void verifyPin(BusCardClient client, String pin) {
        Inputs.pin(pin);
        try {
            client.verifyPin(pin);
        } catch (CardStatusException e) {
            if (e.sw() == CardConstants.SW_PIN_BLOCKED) {
                reportState(client);
            }
            throw e;
        }
        try {
            if (isKiosk()) {
                ensureHolderSession(client, client.getInfo().cardId());
            }
        } catch (BackendException e) {
            // Offline: the reads that need it will ask again.
        }
    }

    /**
     * A KIOSK reads a card's personal data only within a cardholder session: the card proves, with a signature over a
     * backend challenge, that its PIN was entered. Needs the PIN verified in the current card session.
     */
    public void ensureHolderSession(BusCardClient client, String cardId) {
        if (!isKiosk() || backend.hasHolderSession(cardId)) {
            return;
        }
        byte[] challenge = backend.cardChallenge(cardId);
        long counter = client.getInfo().txCounter(); // the counter the card signs with
        byte[] signature;
        try {
            signature = client.attestPin(challenge);
        } catch (CardStatusException e) {
            if (e.sw() == CardConstants.SW_SECURITY_STATUS) {
                throw new ServiceException("Nhập PIN của thẻ trước khi xem hoặc sửa thông tin hành khách");
            }
            throw e;
        }
        backend.openHolderSession(cardId, challenge, signature, counter);
    }

    private boolean isKiosk() {
        Login login = backend.getSession();
        return login != null && login.role() == Role.KIOSK;
    }

    /**
     * After an admin changed the passenger's category, the backend marks the card; the chip gets the new category at
     * the next kiosk or admin contact. Returns the chip data afterwards.
     */
    public CardInfo alignCategory(BusCardClient client, CardInfo info, Card card) {
        if (!card.categoryPendingOnChip()) {
            return info;
        }
        if (info.category() != card.category()) {
            client.updateParams(backend.issuer(), card.category(), info.cardExpiry());
        }
        CardInfo updated = client.getInfo();
        remember(backend.syncCard(updated));
        return updated;
    }

    /** Reports the chip state of a genuine card to the backend, if it can be reached. */
    public void reportState(BusCardClient client) {
        try {
            CardInfo info = client.getInfo();
            if (info.state() != CardState.INSTALLED && check(client, info).genuine()) {
                backend.syncCard(info);
            }
        } catch (BackendException | CardStatusException ignored) {
            // The chip enforces its own state; the backend learns it at the next contact.
        }
    }

    private void remember(Card card) {
        try {
            cache.saveCard(card);
            cache.markBlacklisted(card.cardId(), card.blacklisted());
        } catch (LocalStorageException e) {
            cache.warn(e.getMessage());
        }
    }
}
