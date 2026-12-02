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

/** When each card had which passenger category; fares are judged by the category of the day. */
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

    /** Cards from before the history existed count as always having had their current category. */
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

    /** Every category the card had at some moment between {@code from} and {@code to}. */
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
