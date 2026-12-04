package com.buscard.backend.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;

/** Bằng chứng chủ thẻ đã nhập PIN tại quầy. Chỉ lưu SHA-256 của token. */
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

    /** Người vận hành đã mở phiên; không ai khác dùng được. */
    @Column(nullable = false, length = 64)
    private String username;

    /** SHA-256 của token đăng nhập đã mở phiên; chỉ phiên đăng nhập đó dùng được. Null với các dòng cũ (không dùng được). */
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
