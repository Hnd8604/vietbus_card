package com.buscard.backend.domain;

import com.buscard.common.CardConstants.Category;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;
import java.time.Instant;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

/** A card's category from {@code since} until the next entry. */
@Entity
@Table(name = "card_category_history", indexes = @Index(name = "ix_category_card", columnList = "card_id"))
public class CategoryHistoryEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "card_id", nullable = false, length = 16)
    private String cardId;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(nullable = false, length = 20)
    private Category category;

    @Column(nullable = false)
    private Instant since;

    protected CategoryHistoryEntity() {
    }

    public CategoryHistoryEntity(String cardId, Category category, Instant since) {
        this.cardId = cardId;
        this.category = category;
        this.since = since;
    }

    public Category getCategory() {
        return category;
    }

    public Instant getSince() {
        return since;
    }
}
