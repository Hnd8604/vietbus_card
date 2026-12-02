package com.buscard.backend.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;

/** A one-time challenge the backend gave out for a card to sign. */
@Entity
@Table(name = "card_challenges")
public class CardChallengeEntity {

    @Id
    @Column(length = 32)
    private String challengeHex;

    @Column(name = "card_id", nullable = false, length = 16)
    private String cardId;

    @Column(name = "expires_at", nullable = false)
    private Instant expiresAt;

    protected CardChallengeEntity() {
    }

    public CardChallengeEntity(String challengeHex, String cardId, Instant expiresAt) {
        this.challengeHex = challengeHex;
        this.cardId = cardId;
        this.expiresAt = expiresAt;
    }

    public String getCardId() {
        return cardId;
    }

    public Instant getExpiresAt() {
        return expiresAt;
    }
}
