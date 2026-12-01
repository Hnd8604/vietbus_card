package com.buscard.backend.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

/** A card that readers must refuse. */
@Entity
@Table(name = "blacklist")
public class BlacklistEntity {

    @Id
    @Column(name = "card_id", length = 16)
    private String cardId;

    @Column(nullable = false, length = 255)
    private String reason;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(nullable = false, length = 20)
    private BlacklistSource source;

    @Column(name = "created_by", nullable = false, length = 64)
    private String createdBy;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    protected BlacklistEntity() {
    }

    public BlacklistEntity(String cardId) {
        this.cardId = cardId;
    }

    public void update(String newReason, BlacklistSource newSource, String by, Instant at) {
        this.reason = newReason;
        this.source = newSource;
        this.createdBy = by;
        this.createdAt = at;
    }

    public String getCardId() {
        return cardId;
    }

    public String getReason() {
        return reason;
    }

    public BlacklistSource getSource() {
        return source;
    }

    public String getCreatedBy() {
        return createdBy;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }
}
