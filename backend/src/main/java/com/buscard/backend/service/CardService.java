package com.buscard.backend.service;

import com.buscard.backend.domain.AdminStatus;
import com.buscard.backend.domain.BlacklistEntity;
import com.buscard.backend.domain.BlacklistSource;
import com.buscard.backend.domain.CardEntity;
import com.buscard.backend.domain.CardStatus;
import com.buscard.backend.domain.PassengerEntity;
import com.buscard.backend.domain.Role;
import com.buscard.backend.repo.CardRepository;
import com.buscard.backend.repo.PassengerRepository;
import com.buscard.backend.security.CurrentUser;
import com.buscard.backend.security.Hashes;
import com.buscard.common.CardConstants;
import com.buscard.common.CardConstants.CardState;
import com.buscard.common.CardConstants.Category;
import com.buscard.common.CardConstants.LockReason;
import com.buscard.common.CardConstants.PassType;
import com.buscard.common.RsaKeys;
import jakarta.persistence.criteria.Predicate;
import jakarta.persistence.criteria.Root;
import jakarta.persistence.criteria.Subquery;
import java.security.PublicKey;
import java.security.interfaces.RSAPublicKey;
import java.time.Clock;
import java.time.LocalDate;
import java.util.function.Consumer;
import java.util.regex.Pattern;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Card registry and administrative life cycle. Balance, counter and pass are never set here: they only follow
 * card-signed records (see {@link TransactionService}).
 */
@Service
public class CardService {

    private static final Pattern CARD_ID = Pattern.compile("[A-Za-z0-9_-]{1,16}");

    private final CardRepository cards;
    private final PassengerRepository passengers;
    private final BlacklistService blacklist;
    private final TopUpVoucherService vouchers;
    private final CategoryHistoryService categoryHistory;
    private final AuditService audit;
    private final Clock clock;

    public CardService(CardRepository cards, PassengerRepository passengers, BlacklistService blacklist,
                       TopUpVoucherService vouchers, CategoryHistoryService categoryHistory, AuditService audit,
                       Clock clock) {
        this.cards = cards;
        this.passengers = passengers;
        this.blacklist = blacklist;
        this.vouchers = vouchers;
        this.categoryHistory = categoryHistory;
        this.audit = audit;
        this.clock = clock;
    }

    // ------------------------------------------------------------------ registration & queries

    public CardEntity registerCard(String cardId, String publicKeyBase64, Category category, LocalDate cardExpiry,
                                   Long passengerId) {
        return audit.audited("CARD_REGISTER", cardId, c -> "hành khách " + passengerId + ", đối tượng " + category,
                () -> {
                    if (passengerId == null) {
                        if (category != Category.NORMAL) {
                            throw new ApiException(HttpStatus.CONFLICT,
                                    "Thẻ ưu tiên phải gắn với hành khách thuộc đối tượng đó");
                        }
                    } else {
                        requireOwner(passengerId, category);
                    }
                    return create(cardId, publicKeyBase64, category, cardExpiry, passengerId);
                });
    }

    private CardEntity create(String cardId, String publicKeyBase64, Category category, LocalDate cardExpiry,
                              Long passengerId) {
        if (!CARD_ID.matcher(cardId).matches()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "Mã thẻ gồm 1-16 ký tự chữ, số, '-' hoặc '_'");
        }
        PublicKey key = parseCardKey(publicKeyBase64);
        String hash = Hashes.sha256Hex(key.getEncoded());
        if (cards.existsById(cardId)) {
            throw new ApiException(HttpStatus.CONFLICT, "Mã thẻ đã được đăng ký: " + cardId);
        }
        if (cards.existsByPublicKeyHash(hash)) {
            throw new ApiException(HttpStatus.CONFLICT, "Khóa công khai đã thuộc về một thẻ khác");
        }
        CardEntity card = new CardEntity(cardId, RsaKeys.toBase64(key), CardState.PERSONALIZED, LockReason.NONE,
                category, cardExpiry, clock.instant());
        card.setPublicKeyHash(hash);
        card.setPassengerId(passengerId);
        categoryHistory.record(cardId, category, card.getIssuedAt());
        return cards.save(card);
    }

    /**
     * After an admin changed a passenger's category: every card of theirs that is still in use follows, and stays
     * marked until a counter reports that the chip was updated too. Runs in the caller's transaction.
     */
    void followPassengerCategory(long passengerId, Category category) {
        for (CardEntity listed : cards.findByPassengerId(passengerId)) {
            CardEntity card = lockRow(listed.getCardId());
            CardStatus status = statusOf(card);
            if (status == CardStatus.REVOKED || status == CardStatus.REPLACED || card.getCategory() == category) {
                continue;
            }
            Category old = card.getCategory();
            card.setCategory(category);
            card.setCategoryPendingOnChip(true);
            card.setUpdatedAt(clock.instant());
            categoryHistory.record(card.getCardId(), category, clock.instant());
            audit.record("CARD_CATEGORY", card.getCardId(), old + " -> " + category + " (theo hành khách)", true);
        }
    }

    @Transactional(readOnly = true)
    public CardEntity getCard(String cardId) {
        return cards.findById(cardId).orElseThrow(() -> notFound(cardId));
    }

    @Transactional(readOnly = true)
    public Page<CardEntity> search(String q, CardStatus status, int page, int size) {
        Specification<CardEntity> spec = Specification.where(null);
        if (q != null && !q.isBlank()) {
            spec = spec.and(Specification.<CardEntity>where(Specs.contains(q, "cardId")).or(ownedByMatching(q)));
        }
        if (status != null) {
            spec = spec.and(hasStatus(status));
        }
        return cards.findAll(spec, Specs.page(page, size, Sort.by(Sort.Order.desc("issuedAt"), Sort.Order.asc("cardId"))));
    }

    @Transactional(readOnly = true)
    public long countActive() {
        return cards.count(hasStatus(CardStatus.ACTIVE));
    }

    private static Specification<CardEntity> ownedByMatching(String q) {
        return (root, cq, cb) -> {
            Subquery<Long> ids = cq.subquery(Long.class);
            Root<PassengerEntity> p = ids.from(PassengerEntity.class);
            Specification<PassengerEntity> match = Specs.contains(q, "fullName", "phone");
            ids.select(p.get("id")).where(match.toPredicate(p, null, cb));
            return root.get("passengerId").in(ids);
        };
    }

    // ------------------------------------------------------------------ effective status

    /** Keep in step with {@link #hasStatus}. */
    public CardStatus statusOf(CardEntity c) {
        return switch (c.getAdminStatus()) {
            case LOCKED -> CardStatus.LOCKED;
            case LOST -> CardStatus.LOST;
            case REVOKED -> CardStatus.REVOKED;
            case REPLACED -> CardStatus.REPLACED;
            case NORMAL -> switch (c.getState()) {
                case REVOKED -> CardStatus.REVOKED;
                case LOCKED -> CardStatus.LOCKED;
                case INSTALLED, PERSONALIZED -> CardStatus.NOT_ACTIVATED;
                case ACTIVE -> today().isAfter(c.getCardExpiry()) ? CardStatus.EXPIRED : CardStatus.ACTIVE;
            };
        };
    }

    private Specification<CardEntity> hasStatus(CardStatus status) {
        LocalDate today = today();
        return (root, cq, cb) -> {
            var admin = root.<AdminStatus>get("adminStatus");
            var state = root.<CardState>get("state");
            var expiry = root.<LocalDate>get("cardExpiry");
            Predicate normal = cb.equal(admin, AdminStatus.NORMAL);
            return switch (status) {
                case LOST -> cb.equal(admin, AdminStatus.LOST);
                case REPLACED -> cb.equal(admin, AdminStatus.REPLACED);
                case REVOKED -> cb.or(cb.equal(admin, AdminStatus.REVOKED),
                        cb.and(normal, cb.equal(state, CardState.REVOKED)));
                case LOCKED -> cb.or(cb.equal(admin, AdminStatus.LOCKED),
                        cb.and(normal, cb.equal(state, CardState.LOCKED)));
                case NOT_ACTIVATED -> cb.and(normal, state.in(CardState.INSTALLED, CardState.PERSONALIZED));
                case EXPIRED -> cb.and(normal, cb.equal(state, CardState.ACTIVE), cb.lessThan(expiry, today));
                case ACTIVE -> cb.and(normal, cb.equal(state, CardState.ACTIVE),
                        cb.greaterThanOrEqualTo(expiry, today));
            };
        };
    }

    public String statusReason(CardEntity c, BlacklistEntity entry) {
        if (c.getAdminStatus() != AdminStatus.NORMAL) {
            return c.getAdminReason();
        }
        return switch (statusOf(c)) {
            case LOCKED -> c.getLockReason() == LockReason.PIN
                    ? "Nhập sai PIN quá " + CardConstants.PIN_TRY_LIMIT + " lần" : "Thẻ bị khóa trên chip";
            case EXPIRED -> "Thẻ hết hạn ngày " + c.getCardExpiry();
            case NOT_ACTIVATED -> "Thẻ chưa kích hoạt";
            case REVOKED -> "Thẻ đã bị thu hồi trên chip";
            default -> entry == null ? null : entry.getReason();
        };
    }

    // ------------------------------------------------------------------ life cycle

    public CardEntity lock(String cardId, String reason) {
        return change("CARD_LOCK", cardId, reason, card -> {
            requireStatus(card, AdminStatus.NORMAL, "Thẻ không ở trạng thái bình thường");
            setStatus(card, AdminStatus.LOCKED, reason);
        });
    }

    public CardEntity unlock(String cardId, String reason) {
        return change("CARD_UNLOCK", cardId, reason, card -> {
            requireStatus(card, AdminStatus.LOCKED, "Thẻ không bị khóa bởi quản trị viên");
            setStatus(card, AdminStatus.NORMAL, reason);
        });
    }

    public CardEntity reportLost(String cardId, String reason) {
        return change("CARD_REPORT_LOST", cardId, reason, card -> {
            if (card.getAdminStatus() == AdminStatus.LOST) {
                throw new ApiException(HttpStatus.CONFLICT, "Thẻ đã được báo mất");
            }
            card.setStatusBeforeLost(card.getAdminStatus());
            setStatus(card, AdminStatus.LOST, reason);
            blacklist.put(cardId, "Báo mất: " + reason, BlacklistSource.LOST);
        });
    }

    public CardEntity cancelLost(String cardId, String reason) {
        return change("CARD_CANCEL_LOST", cardId, reason, card -> {
            requireStatus(card, AdminStatus.LOST, "Thẻ không ở trạng thái báo mất");
            // A card that was locked before it was lost stays locked.
            AdminStatus previous = card.getStatusBeforeLost() == null ? AdminStatus.NORMAL : card.getStatusBeforeLost();
            card.setStatusBeforeLost(null);
            setStatus(card, previous, reason);
            blacklist.removeIfFrom(cardId, BlacklistSource.LOST);
        });
    }

    public CardEntity revoke(String cardId, String reason) {
        return change("CARD_REVOKE", cardId, reason, card -> {
            setStatus(card, AdminStatus.REVOKED, reason);
            blacklist.put(cardId, "Thu hồi: " + reason, BlacklistSource.REVOKED);
        });
    }

    /** Gives an anonymous card an owner. */
    public CardEntity linkPassenger(String cardId, long passengerId) {
        return audit.audited("CARD_LINK_PASSENGER", cardId, "hành khách " + passengerId, () -> {
            CardEntity card = lockRow(cardId);
            requireNotTerminal(card);
            if (card.getPassengerId() != null) {
                throw new ApiException(HttpStatus.CONFLICT, "Thẻ đã gắn với hành khách");
            }
            requireOwner(passengerId, card.getCategory());
            card.setPassengerId(passengerId);
            card.setUpdatedAt(clock.instant());
            return cards.save(card);
        });
    }

    private void requireOwner(long passengerId, Category category) {
        PassengerEntity p = passengers.findById(passengerId).orElseThrow(
                () -> new ApiException(HttpStatus.NOT_FOUND, "Không tìm thấy hành khách: " + passengerId));
        if (p.getCategory() != category) {
            throw new ApiException(HttpStatus.CONFLICT,
                    "Đối tượng của thẻ không khớp hành khách (" + p.getCategory() + ")");
        }
    }

    /** Replaces a card, handing its reconciled balance and valid pass over to the new one. */
    public CardEntity reissue(String oldCardId, String newCardId, String publicKeyBase64, LocalDate cardExpiry,
                              String reason) {
        return audit.audited("CARD_REISSUE", oldCardId, c -> "thẻ mới " + newCardId + ", chuyển "
                + c.getPendingTransfer() + " đ; " + reason, () -> {
            CardEntity old = lockRow(oldCardId);
            requireNotTerminal(old);
            PassengerEntity owner = old.getPassengerId() == null ? null
                    : passengers.findById(old.getPassengerId()).orElse(null);
            if (owner == null) {
                throw new ApiException(HttpStatus.CONFLICT, "Thẻ chưa gắn với hành khách nên không thể cấp lại");
            }
            // The balance of a card caught cheating is not reconciled; an admin must clear the case first.
            if (blacklist.find(oldCardId).filter(e -> e.getSource() == BlacklistSource.FRAUD).isPresent()) {
                throw new ApiException(HttpStatus.CONFLICT,
                        "Thẻ đang bị nghi gian lận, cần xử lý và gỡ khỏi danh sách đen trước khi cấp lại");
            }
            CardEntity fresh = create(newCardId, publicKeyBase64, owner.getCategory(), cardExpiry, owner.getId());
            fresh.setReplaces(oldCardId);
            // A transfer the old card never received is still owed to the passenger.
            fresh.setPendingTransfer(old.getBalance() + old.getPendingTransfer());
            old.setPendingTransfer(0);
            vouchers.voidTransfers(oldCardId);
            movePass(old, fresh);

            old.setReplacedBy(newCardId);
            setStatus(old, AdminStatus.REPLACED, reason);
            blacklist.put(oldCardId, "Đã cấp lại thành thẻ " + newCardId, BlacklistSource.REPLACED);
            cards.save(old);
            return cards.save(fresh);
        });
    }

    private void movePass(CardEntity old, CardEntity fresh) {
        if (old.getPassType() != PassType.NONE && stillValid(old.getPassExpiry())) {
            fresh.setTransferPassType(old.getPassType());
            fresh.setTransferPassRoute(old.getPassRoute());
            fresh.setTransferPassExpiry(old.getPassExpiry());
        } else if (old.getTransferPassType() != null && stillValid(old.getTransferPassExpiry())) {
            fresh.setTransferPassType(old.getTransferPassType());
            fresh.setTransferPassRoute(old.getTransferPassRoute());
            fresh.setTransferPassExpiry(old.getTransferPassExpiry());
        }
        old.setTransferPassType(null);
        old.setTransferPassRoute(null);
        old.setTransferPassExpiry(null);
    }

    /** Copies the chip state reported by a counter. Money, counter, pass and admin status are out of reach. */
    public CardEntity syncCard(String cardId, CardState state, LockReason lockReason, Category category,
                               LocalDate cardExpiry) {
        return audit.audited("CARD_SYNC", cardId, c -> "chip " + c.getState() + "/" + c.getLockReason(), () -> {
            CardEntity card = lockRow(cardId);
            if (state == CardState.INSTALLED) {
                throw new ApiException(HttpStatus.BAD_REQUEST, "Thẻ chưa cá nhân hóa");
            }
            if (card.getState() == CardState.REVOKED && state != CardState.REVOKED) {
                throw new ApiException(HttpStatus.CONFLICT, "Thẻ đã thu hồi trên chip, không thể đổi trạng thái");
            }
            if (state == CardState.PERSONALIZED && card.getState() != CardState.PERSONALIZED) {
                throw new ApiException(HttpStatus.CONFLICT, "Thẻ đã kích hoạt không thể về trạng thái chưa kích hoạt");
            }
            card.setState(state);
            card.setLockReason(lockReason);
            boolean admin = CurrentUser.get().is(Role.ADMIN);
            if (admin && cardExpiry != null) {
                card.setCardExpiry(cardExpiry);
            }
            // A passenger's card follows the passenger's category; the chip is reported, not obeyed.
            if (category != null && category != card.getCategory()) {
                if (admin && card.getPassengerId() == null) {
                    card.setCategory(category);
                    categoryHistory.record(cardId, category, clock.instant());
                } else {
                    card.setCategoryPendingOnChip(true);
                }
            }
            if (category == card.getCategory()) {
                card.setCategoryPendingOnChip(false);
            }
            card.setUpdatedAt(clock.instant());
            return cards.save(card);
        });
    }

    // ------------------------------------------------------------------ helpers

    private CardEntity change(String action, String cardId, String reason, Consumer<CardEntity> change) {
        return audit.audited(action, cardId, reason, () -> {
            CardEntity card = lockRow(cardId);
            requireNotTerminal(card);
            change.accept(card);
            return cards.save(card);
        });
    }

    private void setStatus(CardEntity card, AdminStatus status, String reason) {
        card.setAdminStatus(status);
        card.setAdminReason(status == AdminStatus.NORMAL ? null : reason);
        card.setUpdatedAt(clock.instant());
    }

    /** Judged by the effective status: a card revoked on the chip is as final as one revoked by an admin. */
    private void requireNotTerminal(CardEntity card) {
        CardStatus status = statusOf(card);
        if (status == CardStatus.REVOKED || status == CardStatus.REPLACED) {
            throw new ApiException(HttpStatus.CONFLICT, "Thẻ đã " + status + ", không thể thay đổi");
        }
    }

    private static void requireStatus(CardEntity card, AdminStatus expected, String message) {
        if (card.getAdminStatus() != expected) {
            throw new ApiException(HttpStatus.CONFLICT, message + " (" + card.getAdminStatus() + ")");
        }
    }

    private CardEntity lockRow(String cardId) {
        return cards.findForUpdate(cardId).orElseThrow(() -> notFound(cardId));
    }

    private static ApiException notFound(String cardId) {
        return new ApiException(HttpStatus.NOT_FOUND, "Không tìm thấy thẻ: " + cardId);
    }

    private boolean stillValid(LocalDate expiry) {
        return expiry != null && !today().isAfter(expiry);
    }

    private LocalDate today() {
        return LocalDate.now(clock);
    }

    private static PublicKey parseCardKey(String base64) {
        try {
            PublicKey key = RsaKeys.fromBase64(base64);
            if (key instanceof RSAPublicKey rsa && rsa.getModulus().bitLength() == CardConstants.RSA_LEN * 8) {
                return key;
            }
        } catch (IllegalArgumentException e) {
            // reported below
        }
        throw new ApiException(HttpStatus.BAD_REQUEST, "Khóa công khai RSA-1024 không hợp lệ");
    }
}
