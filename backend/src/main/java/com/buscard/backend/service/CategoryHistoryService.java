package com.buscard.backend.service;

import com.buscard.backend.domain.CardEntity;
import com.buscard.backend.domain.CategoryHistoryEntity;
import com.buscard.backend.repo.CategoryHistoryRepository;
import com.buscard.common.CardConstants.Category;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import org.springframework.stereotype.Service;

/** Thời điểm mỗi thẻ thuộc đối tượng hành khách nào; giá vé được xét theo đối tượng của ngày đó. */
@Service
public class CategoryHistoryService {

    private final CategoryHistoryRepository history;
    private final Clock clock;

    public CategoryHistoryService(CategoryHistoryRepository history, Clock clock) {
        this.history = history;
        this.clock = clock;
    }

    void record(String cardId, Category category, Instant since) {
        history.save(new CategoryHistoryEntity(cardId, category, since));
    }

    /** Thẻ có từ trước khi có lịch sử được coi như luôn mang đối tượng hiện tại. */
    Category at(CardEntity card, LocalDateTime time) {
        Instant t = time.atZone(clock.getZone()).toInstant();
        List<CategoryHistoryEntity> entries = history.findByCardIdOrderBySinceAscIdAsc(card.getCardId());
        Category result = entries.isEmpty() ? card.getCategory() : entries.get(0).getCategory();
        for (CategoryHistoryEntity e : entries) {
            if (!e.getSince().isAfter(t)) {
                result = e.getCategory();
            }
        }
        return result;
    }

    /** Mọi đối tượng thẻ đã có tại một thời điểm nào đó giữa {@code from} và {@code to}. */
    Set<Category> within(CardEntity card, LocalDateTime from, LocalDateTime to) {
        Set<Category> result = EnumSet.of(at(card, from));
        Instant start = from.atZone(clock.getZone()).toInstant();
        Instant end = to.atZone(clock.getZone()).toInstant();
        for (CategoryHistoryEntity e : history.findByCardIdOrderBySinceAscIdAsc(card.getCardId())) {
            if (e.getSince().isAfter(start) && !e.getSince().isAfter(end)) {
                result.add(e.getCategory());
            }
        }
        return result;
    }
}
