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
 * Card issuance and life cycle. Issuing and reissuing are resumable: every step looks at what the chip and the
 * backend already know, so calling the same method again continues where a failure stopped it.
 */
public class AdminService {

    /** {@code steps}: what was done, for the operator. */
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

    // ------------------------------------------------------------------ passengers

    public Passenger savePassenger(Long id, PassengerProfile data, byte[] photo) {
        Passenger saved = id == null
                ? backend.createPassenger(data.fullName(), data.dateOfBirth(), data.phone(), data.category())
                : backend.updatePassenger(id, data.fullName(), data.dateOfBirth(), data.phone(), data.category());
        if (photo != null) {
            backend.putPhoto(saved.id(), photo);
        }
        return photo == null ? saved : backend.passenger(saved.id());
    }

    /** Links a passenger to a card that has none; the passenger must have the category of the card. */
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

    // ------------------------------------------------------------------ issue

    /** The unfinished issuance of the inserted card, or null. */
    public IssueDraft draftFor(CardInfo info) {
        return info.state() == CardState.INSTALLED ? null : cache.draft(info.cardId());
    }

    /**
     * Issues the inserted card to a passenger, or resumes doing so. {@code cardId} and {@code expiry} are only used
     * while the chip is blank; {@code pin} becomes the PIN of a blank card and must match it when resuming.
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

    /** Replaces {@code oldCardId} by the inserted card, moving balance and remaining pass, or resumes doing so. */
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
            // Move what is still waiting on this machine first: the transferred balance is the reconciled one.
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

    /** Continues whatever issuance the inserted card is in the middle of. */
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
        // Check everything that could fail later before the chip changes irreversibly.
        if (backend.card(draft.cardId()) != null) {
            throw new ServiceException("Mã thẻ " + draft.cardId() + " đã tồn tại trên hệ thống");
        }
        var issuerKey = backend.issuerPublicKey();
        cache.saveDraft(draft);
        client.personalize(draft.cardId(), expiry, category, issuerKey, pin);
        steps.add("Cá nhân hóa chip, sinh khóa RSA trên thẻ");
        return client.getInfo();
    }

    /** Registered card in the slot -> active, known to the backend as active, profile written. */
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

    /** Moves pendingTransfer and transferPass onto the new chip; each is executed at most once. */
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
     * Makes sure the backend has every record of the chip. While one is missing it may be the transfer itself, so
     * repeating the transfer is refused.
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

    // ------------------------------------------------------------------ status, with or without the card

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
     * Brings the inserted chip in line with the status decided at the backend and reports the chip state back.
     * Returns what changed on the chip.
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

    // ------------------------------------------------------------------ chip maintenance

    public LocalDate renew(BusCardClient client, String yearsText) {
        int years = Inputs.years(yearsText);
        CardInfo info = client.getInfo();
        requireGenuine(client, info);
        info = client.getInfo(); // the category may just have been brought up to date
        LocalDate expiry = LocalDate.now().plusYears(years);
        client.updateParams(backend.issuer(), info.category(), expiry);
        backend.syncCard(client.getInfo());
        return expiry;
    }

    /** Changes the passenger's category at the backend and on the chip. */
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
     * Sets a new PIN. The chip wipes the encrypted area, so it is rewritten from the backend record, which is
     * fetched before the chip is touched.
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

    /** Rewrites profile and photo on the card from the passenger record. */
    public void restoreProfile(BusCardClient client, String pin) {
        Card card = requireGenuine(client, client.getInfo()).card();
        if (card.passengerId() == null) {
            throw new ServiceException("Thẻ chưa gắn với hành khách");
        }
        profiles.restore(client, pin, card.passengerId());
        backend.syncCard(client.getInfo()); // e.g. finishing a PIN reset: the chip is usable again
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
