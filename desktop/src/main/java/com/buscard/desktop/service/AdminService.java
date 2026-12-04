package com.buscard.desktop.service;

import com.buscard.common.BusCardClient;
import com.buscard.common.CardConstants.CardState;
import com.buscard.common.CardConstants.Category;
import com.buscard.common.CardConstants.LockReason;
import com.buscard.common.CardConstants.PassType;
import com.buscard.common.CardInfo;
import com.buscard.common.PassengerProfile;
import com.buscard.common.RsaKeys;
import com.buscard.common.TxRecord;
import com.buscard.desktop.net.Api.Card;
import com.buscard.desktop.net.Api.Passenger;
import com.buscard.desktop.net.Api.TransferPass;
import com.buscard.desktop.net.BackendClient;
import com.buscard.desktop.net.LocalCache;
import com.buscard.desktop.net.LocalCache.IssueDraft;
import com.buscard.desktop.service.CardVerifier.Check;
import com.buscard.desktop.service.TransactionService.Outcome;
import com.buscard.desktop.service.TransactionService.Status;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

/**
 * Phát hành thẻ và vòng đời thẻ. Phát hành và cấp lại có thể tiếp tục: mỗi bước xem chip và
 * backend đã biết gì, nên gọi lại cùng phương thức sẽ tiếp tục từ chỗ lỗi đã dừng nó.
 */
public class AdminService {

    /** {@code steps}: những gì đã làm, để người vận hành xem. */
    public record IssueResult(Card card, List<String> steps) {
    }

    private final BackendClient backend;
    private final LocalCache cache;
    private final CardVerifier verifier;
    private final TransactionService transactions;
    private final ProfileService profiles;

    public AdminService(BackendClient backend, LocalCache cache, CardVerifier verifier,
                        TransactionService transactions, ProfileService profiles) {
        this.backend = backend;
        this.cache = cache;
        this.verifier = verifier;
        this.transactions = transactions;
        this.profiles = profiles;
    }

    // ------------------------------------------------------------------ hành khách

    public Passenger savePassenger(Long id, PassengerProfile data, byte[] photo) {
        Passenger saved = id == null
                ? backend.createPassenger(data.fullName(), data.dateOfBirth(), data.phone(), data.category())
                : backend.updatePassenger(id, data.fullName(), data.dateOfBirth(), data.phone(), data.category());
        if (photo != null) {
            backend.putPhoto(saved.id(), photo);
        }
        return photo == null ? saved : backend.passenger(saved.id());
    }

    /** Gắn hành khách vào thẻ chưa có ai; hành khách phải có đối tượng của thẻ. */
    public Card linkPassenger(String cardId, long passengerId) {
        Card card = backend.card(cardId);
        if (card == null) {
            throw new ServiceException("Không tìm thấy thẻ " + cardId);
        }
        if (card.passengerId() != null) {
            throw new ServiceException("Thẻ đã gắn với hành khách " + card.passengerName());
        }
        Passenger p = backend.passenger(passengerId);
        if (p.category() != card.category()) {
            throw new ServiceException("Đối tượng của hành khách (" + p.category().label + ") không khớp thẻ ("
                    + card.category().label + ")");
        }
        return backend.linkPassenger(cardId, passengerId);
    }

    // ------------------------------------------------------------------ phát hành

    /** Lần phát hành chưa xong của thẻ đang cắm, hoặc null. */
    public IssueDraft draftFor(CardInfo info) {
        return info.state() == CardState.INSTALLED ? null : cache.draft(info.cardId());
    }

    /**
     * Phát hành thẻ đang cắm cho hành khách, hoặc tiếp tục việc đó. {@code cardId} và {@code expiry} chỉ dùng
     * khi chip còn trắng; {@code pin} thành PIN của thẻ trắng và phải khớp khi tiếp tục.
     */
    public IssueResult issue(BusCardClient client, String cardId, LocalDate expiry, long passengerId, String pin) {
        Inputs.pin(pin);
        List<String> steps = new ArrayList<>();
        Passenger passenger = backend.passenger(passengerId);
        CardInfo info = client.getInfo();
        if (info.state() == CardState.INSTALLED) {
            info = personalize(client, new IssueDraft(Inputs.cardId(cardId), passengerId, null, null), expiry,
                    passenger.category(), pin, steps);
        }
        requireUnfinished(info);
        Card card = backend.card(info.cardId());
        if (card == null) {
            if (info.category() != passenger.category()) {
                throw new ServiceException("Thẻ đã cá nhân hóa cho đối tượng " + info.category().label
                        + ", không khớp hành khách (" + passenger.category().label + ")");
            }
            card = backend.registerCard(info.cardId(), RsaKeys.toBase64(client.getPublicKey()), info.category(),
                    info.cardExpiry(), passengerId);
            steps.add("Đăng ký thẻ trên Backend");
        }
        requireSameKey(client, card);
        if (card.passengerId() != null && card.passengerId() != passengerId) {
            throw new ServiceException("Thẻ đã được đăng ký cho hành khách khác (#" + card.passengerId() + ")");
        }
        if (card.passengerId() == null) {
            card = linkPassenger(card.cardId(), passengerId);
            steps.add("Gắn thẻ với hành khách");
        }
        return finish(client, card, pin, steps);
    }

    /** Thay {@code oldCardId} bằng thẻ đang cắm, chuyển số dư và vé tháng còn lại, hoặc tiếp tục việc đó. */
    public IssueResult reissue(BusCardClient client, String oldCardId, String newCardId, LocalDate expiry,
                               String reason, String pin, LocalDateTime now) {
        Inputs.pin(pin);
        List<String> steps = new ArrayList<>();
        Card old = backend.card(oldCardId);
        if (old == null) {
            throw new ServiceException("Không tìm thấy thẻ cũ " + oldCardId);
        }
        if (old.passengerId() == null) {
            throw new ServiceException("Thẻ cũ chưa gắn với hành khách nên không cấp lại được");
        }
        Passenger passenger = backend.passenger(old.passengerId());
        CardInfo info = client.getInfo();
        if (info.state() == CardState.INSTALLED) {
            if (old.replacedBy() != null || "REVOKED".equals(old.adminStatus())) {
                throw new ServiceException("Thẻ cũ " + (old.replacedBy() != null ? "đã được cấp lại thành "
                        + old.replacedBy() : "đã bị thu hồi"));
            }
            String why = Inputs.reason(reason);
            if (backend.blacklist().stream().anyMatch(e -> oldCardId.equals(e.cardId())
                    && "FRAUD".equals(e.source()))) {
                throw new ServiceException("Thẻ cũ bị đánh dấu gian lận; phải gỡ khỏi danh sách đen trước khi cấp lại");
            }
            // Chuyển những gì còn chờ trên máy này trước: số dư được chuyển là số dư đã đối soát.
            transactions.syncAll();
            if (!transactions.queue().pendingFor(oldCardId).isEmpty()) {
                throw new ServiceException("Thẻ cũ còn giao dịch chưa đồng bộ trên máy này, hãy đồng bộ trước");
            }
            info = personalize(client, new IssueDraft(Inputs.cardId(newCardId), passenger.id(), oldCardId, why),
                    expiry, passenger.category(), pin, steps);
        }
        requireUnfinished(info);
        Card card = backend.card(info.cardId());
        if (card == null) {
            IssueDraft draft = cache.draft(info.cardId());
            card = backend.reissue(oldCardId, info.cardId(), RsaKeys.toBase64(client.getPublicKey()),
                    info.cardExpiry(), draft != null && draft.reason() != null ? draft.reason()
                            : Inputs.reason(reason));
            steps.add("Đăng ký thẻ thay thế, thẻ cũ " + oldCardId + " bị vô hiệu");
        }
        requireSameKey(client, card);
        if (!oldCardId.equals(card.replaces())) {
            throw new ServiceException("Thẻ đang cắm không phải thẻ thay thế của " + oldCardId);
        }
        IssueResult finished = finish(client, card, pin, steps);
        return new IssueResult(transfer(client, finished.card(), pin, now, steps), steps);
    }

    /** Tiếp tục bất kỳ lần phát hành nào thẻ đang cắm còn dang dở. */
    public IssueResult resume(BusCardClient client, String pin, LocalDateTime now) {
        CardInfo info = client.getInfo();
        IssueDraft draft = draftFor(info);
        Card card = info.state() == CardState.INSTALLED ? null : backend.card(info.cardId());
        if (card != null && card.replaces() != null) {
            return reissue(client, card.replaces(), null, null, "", pin, now);
        }
        if (draft != null && draft.replacesCardId() != null) {
            return reissue(client, draft.replacesCardId(), null, null, draft.reason(), pin, now);
        }
        Long passengerId = card != null && card.passengerId() != null ? card.passengerId()
                : draft == null ? null : draft.passengerId();
        if (passengerId == null) {
            throw new ServiceException("Không có phiên phát hành dở dang cho thẻ này; hãy chọn hành khách rồi phát hành");
        }
        return issue(client, null, null, passengerId, pin);
    }

    private CardInfo personalize(BusCardClient client, IssueDraft draft, LocalDate expiry, Category category,
                                 String pin, List<String> steps) {
        if (expiry == null) {
            throw new ServiceException("Chưa có thời hạn thẻ");
        }
        // Kiểm tra mọi thứ có thể lỗi về sau trước khi chip thay đổi không thể đảo ngược.
        if (backend.card(draft.cardId()) != null) {
            throw new ServiceException("Mã thẻ " + draft.cardId() + " đã tồn tại trên hệ thống");
        }
        var issuerKey = backend.issuerPublicKey();
        cache.saveDraft(draft);
        client.personalize(draft.cardId(), expiry, category, issuerKey, pin);
        steps.add("Cá nhân hóa chip, sinh khóa RSA trên thẻ");
        return client.getInfo();
    }

    /** Thẻ đã đăng ký trong khe -> hoạt động, backend biết là đang hoạt động, hồ sơ đã ghi. */
    private IssueResult finish(BusCardClient client, Card card, String pin, List<String> steps) {
        if (client.getInfo().state() == CardState.PERSONALIZED) {
            client.activate(backend.issuer());
            steps.add("Kích hoạt thẻ");
        }
        CardInfo info = client.getInfo();
        Card current = backend.syncCard(info);
        verifier.verifyPin(client, pin);
        if (card.passengerId() != null && profiles.complete(client, profiles.snapshot(card.passengerId()))) {
            steps.add("Ghi hồ sơ mã hóa AES lên thẻ");
        }
        cache.saveCard(current);
        cache.removeDraft(info.cardId());
        return new IssueResult(current, steps);
    }

    /** Chuyển pendingTransfer và transferPass sang chip mới; mỗi thứ được thực hiện tối đa một lần. */
    private Card transfer(BusCardClient client, Card card, String pin, LocalDateTime now, List<String> steps) {
        if (card.pendingTransfer() > 0 || card.transferPass() != null) {
            card = settle(client, card.cardId());
        }
        if (card.pendingTransfer() > 0) {
            verifier.verifyPin(client, pin);
            TxRecord tx = client.topUp(backend.issuer(BackendClient.PURPOSE_TRANSFER), card.pendingTransfer(), now);
            requireAccepted(transactions.submit(tx, true));
            steps.add("Chuyển số dư " + Money.format(tx.amount()));
            card = backend.card(card.cardId());
        }
        TransferPass pass = card.transferPass();
        if (pass != null && pass.passType() != null && pass.passType() != PassType.NONE) {
            if (!pass.passExpiry().isAfter(now.toLocalDate())) {
                steps.add("Vé tháng cũ hết hạn trong hôm nay nên không chuyển");
                return card;
            }
            int route = pass.passRoute() == null ? 0 : pass.passRoute();
            verifier.verifyPin(client, pin);
            TxRecord tx = client.buyPass(backend.issuer(BackendClient.PURPOSE_TRANSFER), pass.passType(), route,
                    pass.passExpiry(), 0, now);
            requireAccepted(transactions.submit(tx, pass.passType(), route, pass.passExpiry(), true));
            steps.add("Chuyển vé tháng " + Labels.pass(pass.passType(), route, pass.passExpiry()));
            card = backend.card(card.cardId());
        }
        return card;
    }

    /**
     * Đảm bảo backend có mọi bản ghi của chip. Khi còn thiếu một bản ghi thì đó có thể chính là khoản chuyển, nên
     * việc chuyển lại bị từ chối.
     */
    private Card settle(BusCardClient client, String cardId) {
        transactions.syncAll();
        CardInfo info = client.getInfo();
        Card card = backend.card(cardId);
        if (info.txCounter() > card.lastTxCounter()) {
            transactions.recoverLast(client, info, card.lastTxCounter());
            card = backend.card(cardId);
        }
        if (info.txCounter() > card.lastTxCounter()) {
            throw new ServiceException("Thẻ mới còn giao dịch chưa đối soát với Backend; hãy đồng bộ hàng đợi "
                    + "(và xem danh sách bị từ chối) trước khi tiếp tục chuyển số dư");
        }
        return card;
    }

    private static void requireAccepted(Outcome outcome) {
        if (outcome.status() != Status.ACCEPTED) {
            throw new ServiceException(outcome.message() + " Cắm lại thẻ và bấm tiếp tục khi đã đồng bộ.");
        }
    }

    private static void requireUnfinished(CardInfo info) {
        if (info.state() != CardState.PERSONALIZED && info.state() != CardState.ACTIVE) {
            throw new ServiceException("Thẻ đang cắm không phát hành được: " + Labels.state(info, LocalDate.now()));
        }
    }

    private static void requireSameKey(BusCardClient client, Card card) {
        if (!RsaKeys.fromBase64(card.publicKeyX509()).equals(client.getPublicKey())) {
            throw new ServiceException("Mã thẻ " + card.cardId() + " đã đăng ký với khóa của thẻ khác. "
                    + "Cần làm trắng thẻ này và phát hành với mã mới.");
        }
    }

    // ------------------------------------------------------------------ trạng thái, có hoặc không có thẻ

    public Card lock(String cardId, String reason) {
        return backend.cardAction(cardId, "lock", Inputs.reason(reason));
    }

    public Card unlock(String cardId, String reason) {
        return backend.cardAction(cardId, "unlock", Inputs.reason(reason));
    }

    public Card reportLost(String cardId, String reason) {
        return remember(backend.cardAction(cardId, "report-lost", Inputs.reason(reason)));
    }

    public Card cancelLost(String cardId, String reason) {
        return remember(backend.cardAction(cardId, "cancel-lost", Inputs.reason(reason)));
    }

    public Card revoke(String cardId, String reason) {
        return remember(backend.cardAction(cardId, "revoke", Inputs.reason(reason)));
    }

    private Card remember(Card card) {
        cache.saveCard(card);
        cache.markBlacklisted(card.cardId(), card.blacklisted());
        return card;
    }

    /**
     * Đưa chip đang cắm về khớp với trạng thái đã quyết định ở backend và báo lại trạng thái chip.
     * Trả về những gì đã thay đổi trên chip.
     */
    public String applyStatusToChip(BusCardClient client) {
        CardInfo info = client.getInfo();
        Card card = requireGenuine(client, info).card();
        String admin = card.adminStatus() == null ? "NORMAL" : card.adminStatus();
        CardState target = switch (admin) {
            case "LOCKED", "LOST" -> CardState.LOCKED;
            case "REVOKED", "REPLACED" -> CardState.REVOKED;
            default -> card.blacklisted() ? CardState.LOCKED : CardState.ACTIVE;
        };
        boolean changeable = info.state() == CardState.ACTIVE || info.state() == CardState.LOCKED;
        boolean pinLocked = info.state() == CardState.LOCKED && info.lockReason() == LockReason.PIN;
        String done;
        if (!changeable || info.state() == target) {
            done = "Chip không cần thay đổi (" + Labels.state(info.state()) + ")";
        } else if (pinLocked && target != CardState.REVOKED) {
            done = "Chip đang khóa do sai PIN, hãy dùng chức năng đặt lại PIN";
        } else {
            client.setStatus(backend.issuer(), target);
            done = "Chip đã chuyển sang: " + Labels.state(target);
        }
        backend.syncCard(client.getInfo());
        return done;
    }

    // ------------------------------------------------------------------ bảo trì chip

    public LocalDate renew(BusCardClient client, String yearsText) {
        int years = Inputs.years(yearsText);
        CardInfo info = client.getInfo();
        requireGenuine(client, info);
        info = client.getInfo(); // đối tượng có thể vừa được cập nhật
        LocalDate expiry = LocalDate.now().plusYears(years);
        client.updateParams(backend.issuer(), info.category(), expiry);
        backend.syncCard(client.getInfo());
        return expiry;
    }

    /** Đổi đối tượng của hành khách ở backend và trên chip. */
    public void changeCategory(BusCardClient client, Category category) {
        CardInfo info = client.getInfo();
        Card card = requireGenuine(client, info).card();
        if (card.passengerId() == null) {
            throw new ServiceException("Thẻ chưa gắn với hành khách");
        }
        Passenger p = backend.passenger(card.passengerId());
        backend.updatePassenger(p.id(), p.fullName(), p.dateOfBirth(), p.phone(), category);
        client.updateParams(backend.issuer(), category, info.cardExpiry());
        backend.syncCard(client.getInfo());
    }

    /**
     * Đặt PIN mới. Chip xóa vùng mã hóa, nên nó được ghi lại từ bản ghi ở backend, bản ghi này
     * được lấy về trước khi đụng đến chip.
     */
    public void resetPin(BusCardClient client, String newPin) {
        Inputs.pin(newPin);
        CardInfo info = client.getInfo();
        Card card = requireGenuine(client, info).card();
        if (card.passengerId() == null) {
            throw new ServiceException("Thẻ chưa gắn với hành khách nên không có dữ liệu để ghi lại hồ sơ");
        }
        ProfileService.Snapshot snapshot = profiles.snapshot(card.passengerId());
        client.unblockPin(backend.issuer(), newPin);
        profiles.workspace().clear();
        CardInfo after = client.getInfo();
        if (after.state() == CardState.LOCKED) {
            backend.syncCard(after);
            throw new ServiceException("Đã đặt lại PIN, nhưng thẻ vẫn đang bị quản trị khóa. Sau khi mở khóa, "
                    + "dùng chức năng ghi lại hồ sơ.");
        }
        try {
            verifier.verifyPin(client, newPin);
            profiles.write(client, snapshot);
        } catch (RuntimeException e) {
            throw new ServiceException("Đã đặt lại PIN nhưng chưa ghi lại được hồ sơ: " + Errors.describe(e)
                    + ". Dùng chức năng ghi lại hồ sơ.", e);
        }
        backend.syncCard(after);
    }

    /** Ghi lại hồ sơ và ảnh trên thẻ từ bản ghi hành khách. */
    public void restoreProfile(BusCardClient client, String pin) {
        Card card = requireGenuine(client, client.getInfo()).card();
        if (card.passengerId() == null) {
            throw new ServiceException("Thẻ chưa gắn với hành khách");
        }
        profiles.restore(client, pin, card.passengerId());
        backend.syncCard(client.getInfo()); // ví dụ hoàn tất đặt lại PIN: chip dùng được trở lại
    }

    private Check requireGenuine(BusCardClient client, CardInfo info) {
        if (info.state() == CardState.INSTALLED) {
            throw new ServiceException("Thẻ trắng, chưa được phát hành");
        }
        if (info.state() == CardState.REVOKED) {
            throw new ServiceException("Chip đã bị thu hồi vĩnh viễn");
        }
        Check check = verifier.check(client, info);
        if (!check.online()) {
            throw new ServiceException("Thao tác này cần kết nối Backend");
        }
        if (!check.genuine()) {
            throw new ServiceException(check.message());
        }
        if (check.ok()) {
            verifier.alignCategory(client, info, check.card());
        }
        return check;
    }
}
