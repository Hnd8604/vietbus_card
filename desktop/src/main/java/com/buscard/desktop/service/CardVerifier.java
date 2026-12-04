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
 * Quyết định thẻ đang cắm có phải thẻ thật, dùng được mà backend đã đăng ký không: khóa đã đăng ký + chuỗi thử thách
 * RSA, danh sách đen, trạng thái quản trị. Khi ngoại tuyến thì dựa vào dữ liệu đã lưu đệm trước đó và từ chối thẻ lạ.
 */
public class CardVerifier {

    public enum Verdict { OK, UNKNOWN, UNKNOWN_OFFLINE, CLONE, ROLLBACK, BLACKLISTED, BLOCKED, EXPIRED, NO_BLACKLIST }

    /** {@code card} là null với thẻ lạ. {@code online} cho biết backend có trả lời hay không. */
    public record Check(Verdict verdict, boolean online, Card card, String message) {

        public boolean ok() {
            return verdict == Verdict.OK;
        }

        /** Thẻ đã chứng minh nó giữ khóa đã đăng ký. */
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

    /** {@code queue}: các bản ghi máy này giữ nhưng chưa gửi cũng được tính là bộ đếm đã thấy. */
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
        // Khóa thẻ đưa ra không bao giờ được tin, chỉ được so sánh; chuỗi thử thách chứng minh việc sở hữu.
        if (!Arrays.equals(registered.getEncoded(), client.getPublicKey().getEncoded())
                || !client.authenticate(registered, info)) {
            return new Check(Verdict.CLONE, online, card,
                    "Phát hiện thẻ giả mạo hoặc sao chép: chữ ký RSA không khớp khóa đã đăng ký");
        }
        // Bản sao ảnh thẻ giữ khóa thật; bộ đếm của nó, được ký trong chuỗi thử thách, sẽ làm lộ nó.
        // Khi ngoại tuyến, bộ đếm cuối cùng máy này biết backend đang giữ (lưu đệm ở mỗi lần tra cứu và mỗi bản ghi
        // đã gửi) đóng vai backend: bộ đếm của thẻ thật chỉ tăng, bất kể các máy khác đã làm gì.
        // Các bản ghi còn trong hàng đợi ở đây cũng được tính: bản sao đưa ra sau khi máy này thấy bản gốc đi tiếp sẽ bị từ chối.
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

    /** Xác minh PIN; khi việc đó khóa thẻ, backend được báo ngay. */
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
            // Ngoại tuyến: các lần đọc cần nó sẽ hỏi lại.
        }
    }

    /**
     * KIOSK chỉ đọc dữ liệu cá nhân của thẻ trong phiên chủ thẻ: thẻ chứng minh, bằng chữ ký trên
     * chuỗi thử thách của backend, rằng PIN của nó đã được nhập. Cần PIN đã được xác minh trong phiên thẻ hiện tại.
     */
    public void ensureHolderSession(BusCardClient client, String cardId) {
        if (!isKiosk() || backend.hasHolderSession(cardId)) {
            return;
        }
        byte[] challenge = backend.cardChallenge(cardId);
        long counter = client.getInfo().txCounter(); // bộ đếm mà thẻ dùng để ký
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
     * Sau khi admin đổi đối tượng của hành khách, backend đánh dấu thẻ; chip nhận đối tượng mới ở
     * lần tiếp xúc kế tiếp với máy bán vé hoặc admin. Trả về dữ liệu chip sau đó.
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

    /** Báo trạng thái chip của một thẻ thật lên backend, nếu kết nối được. */
    public void reportState(BusCardClient client) {
        try {
            CardInfo info = client.getInfo();
            if (info.state() != CardState.INSTALLED && check(client, info).genuine()) {
                backend.syncCard(info);
            }
        } catch (BackendException | CardStatusException ignored) {
            // Chip tự áp dụng trạng thái của nó; backend biết được ở lần tiếp xúc kế tiếp.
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
