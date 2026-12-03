package com.buscard.backend.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;

/** Proof that the card holder entered the PIN at a counter. Only the token's SHA-256 is stored. */
@Entity
@Table(name = "holder_sessions")
public class HolderSessionEntity {

    @Id
    @Column(name = "token_hash", length = 64)
    private String tokenHash;

    @Column(name = "card_id", nullable = false, length = 16)
    private String cardId;

    @Column(name = "passenger_id")
    private Long passengerId;

    /** The operator who opened it; nobody else can use it. */
    @Column(nullable = false, length = 64)
    private String username;

    /** SHA-256 of the login token that opened it; only that login can use it. Null for older rows (unusable). */
    @Column(name = "auth_token_hash", length = 64)
    private String authTokenHash;

    @Column(name = "expires_at", nullable = false)
    private Instant expiresAt;

    protected HolderSessionEntity() {
    }

    public HolderSessionEntity(String tokenHash, String cardId, Long passengerId, String username,
                               String authTokenHash, Instant expiresAt) {
        this.authTokenHash = authTokenHash;
        this.tokenHash = tokenHash;
        this.cardId = cardId;
        this.passengerId = passengerId;
        this.username = username;
        this.expiresAt = expiresAt;
    }

    public String getCardId() {
        return cardId;
    }

    public Long getPassengerId() {
        return passengerId;
    }

    public String getUsername() {
        return username;
    }

    public String getAuthTokenHash() {
        return authTokenHash;
    }

    public Instant getExpiresAt() {
        return expiresAt;
    }
}
