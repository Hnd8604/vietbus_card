package com.buscard.desktop.service;

import com.buscard.common.BusCardClient;
import com.buscard.common.CardInfo;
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

    public enum Verdict { OK, UNKNOWN, UNKNOWN_OFFLINE, CLONE, BLACKLISTED, BLOCKED, EXPIRED, NO_BLACKLIST }

    /** {@code card} is null for unknown cards. {@code online} tells whether the backend answered. */
    public record Check(Verdict verdict, boolean online, Card card, String message) {

        public boolean ok() {
            return verdict == Verdict.OK;
        }

        /** The card proved it holds the registered key. */
        public boolean genuine() {
            return verdict != Verdict.UNKNOWN && verdict != Verdict.UNKNOWN_OFFLINE && verdict != Verdict.CLONE;
        }
    }

    private final BackendClient backend;
    private final LocalCache cache;
    private final BlacklistService blacklist;

    public CardVerifier(BackendClient backend, LocalCache cache, BlacklistService blacklist) {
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

    private void remember(Card card) {
        try {
            cache.saveCard(card);
            cache.markBlacklisted(card.cardId(), card.blacklisted());
        } catch (LocalStorageException e) {
            cache.warn(e.getMessage());
        }
    }
}
