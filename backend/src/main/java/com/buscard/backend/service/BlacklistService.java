package com.buscard.backend.service;

import com.buscard.backend.domain.AdminStatus;
import com.buscard.backend.domain.BlacklistEntity;
import com.buscard.backend.domain.BlacklistSource;
import com.buscard.backend.domain.CardEntity;
import com.buscard.backend.repo.BlacklistRepository;
import com.buscard.backend.repo.CardRepository;
import com.buscard.backend.security.CurrentUser;
import java.time.Clock;
import java.util.List;
import java.util.Optional;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** The list of cards readers must refuse. Entries only change while the card row is locked. */
@Service
public class BlacklistService {

    private final BlacklistRepository entries;
    private final CardRepository cards;
    private final AuditService audit;
    private final Clock clock;

    public BlacklistService(BlacklistRepository entries, CardRepository cards, AuditService audit, Clock clock) {
        this.entries = entries;
        this.cards = cards;
        this.audit = audit;
        this.clock = clock;
    }

    @Transactional(readOnly = true)
    public List<BlacklistEntity> list() {
        return entries.findAllByOrderByCreatedAtDesc();
    }

    public Optional<BlacklistEntity> find(String cardId) {
        return entries.findById(cardId);
    }

    public boolean contains(String cardId) {
        return entries.existsById(cardId);
    }

    public BlacklistEntity addManually(String cardId, String reason) {
        return audit.audited("BLACKLIST_ADD", cardId, "MANUAL: " + reason, () -> {
            lock(cardId);
            if (!put(cardId, reason, BlacklistSource.MANUAL)) {
                throw new ApiException(HttpStatus.CONFLICT, "Thẻ đã có trong danh sách đen: " + cardId);
            }
            return entries.findById(cardId).orElseThrow();
        });
    }

    public void remove(String cardId) {
        audit.audited("BLACKLIST_REMOVE", cardId, e -> e.getSource() + ": " + e.getReason(), () -> {
            CardEntity card = lock(cardId);
            BlacklistEntity entry = entries.findById(cardId).orElseThrow(
                    () -> new ApiException(HttpStatus.NOT_FOUND, "Thẻ không có trong danh sách đen: " + cardId));
            AdminStatus status = card.getAdminStatus();
            if (status.isTerminal()) {
                throw new ApiException(HttpStatus.CONFLICT, "Thẻ đã " + status + ", không thể gỡ khỏi danh sách đen");
            }
            if (status == AdminStatus.LOST) {
                throw new ApiException(HttpStatus.CONFLICT, "Thẻ đang báo mất, hãy hủy báo mất trước");
            }
            entries.delete(entry);
            return entry;
        });
    }

    /**
     * Adds or upgrades the entry; the caller holds the card lock.
     *
     * @return false if an entry of equal or stronger source already exists
     */
    boolean put(String cardId, String reason, BlacklistSource source) {
        Optional<BlacklistEntity> existing = entries.findById(cardId);
        if (existing.isPresent() && existing.get().getSource().compareTo(source) >= 0) {
            return false;
        }
        BlacklistEntity entry = existing.orElseGet(() -> new BlacklistEntity(cardId));
        entry.update(reason, source, CurrentUser.get().username(), clock.instant());
        entries.save(entry);
        return true;
    }

    /** Removes the entry only if it comes from {@code source}; the caller holds the card lock. */
    void removeIfFrom(String cardId, BlacklistSource source) {
        entries.findById(cardId).filter(e -> e.getSource() == source).ifPresent(entries::delete);
    }

    private CardEntity lock(String cardId) {
        return cards.findForUpdate(cardId).orElseThrow(
                () -> new ApiException(HttpStatus.NOT_FOUND, "Không tìm thấy thẻ: " + cardId));
    }
}
