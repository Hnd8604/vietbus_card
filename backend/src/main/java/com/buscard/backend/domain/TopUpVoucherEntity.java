package com.buscard.backend.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;
import com.buscard.common.CardConstants.PassType;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import org.hibernate.annotations.ColumnDefault;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

/**
 * One TOP_UP or BUY_PASS signature handed out by the issuer. The card challenge is single-use, so it can run at most
 * once.
 */
@Entity
@Table(name = "top_up_vouchers", indexes = @Index(name = "ix_voucher_card", columnList = "card_id"))
public class TopUpVoucherEntity {

    public enum Status {
        UNUSED, USED, VOID
    }

    public enum Kind {
        TOP_UP, BUY_PASS
    }

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "card_id", nullable = false, length = 16)
    private String cardId;

    @Column(nullable = false)
    private long amount;

    /** The date-time in the signed payload, which the card copies into its record. */
    @Column(name = "payload_time", nullable = false)
    private LocalDateTime payloadTime;

    @Column(name = "is_transfer", nullable = false)
    private boolean transfer;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @ColumnDefault("'TOP_UP'")
    @Column(nullable = false, length = 10)
    private Kind kind = Kind.TOP_UP;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "pass_type", length = 20)
    private PassType passType;

    @Column(name = "pass_route")
    private Integer passRoute;

    @Column(name = "pass_expiry")
    private LocalDate passExpiry;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(nullable = false, length = 10)
    private Status status;

    @Column(name = "tx_counter")
    private Long txCounter;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    protected TopUpVoucherEntity() {
    }

    public TopUpVoucherEntity(String cardId, long amount, LocalDateTime payloadTime, boolean transfer, Instant now) {
        this.cardId = cardId;
        this.amount = amount;
        this.payloadTime = payloadTime;
        this.transfer = transfer;
        this.status = Status.UNUSED;
        this.createdAt = now;
    }

    /** A BUY_PASS voucher. */
    public TopUpVoucherEntity(String cardId, long price, LocalDateTime payloadTime, boolean transfer, PassType type,
                              int route, LocalDate expiry, Instant now) {
        this(cardId, price, payloadTime, transfer, now);
        this.kind = Kind.BUY_PASS;
        this.passType = type;
        this.passRoute = route;
        this.passExpiry = expiry;
    }

    public long getAmount() {
        return amount;
    }

    public PassType getPassType() {
        return passType;
    }

    public Integer getPassRoute() {
        return passRoute;
    }

    public LocalDateTime getPayloadTime() {
        return payloadTime;
    }

    public LocalDate getPassExpiry() {
        return passExpiry;
    }

    public void use(long counter) {
        this.status = Status.USED;
        this.txCounter = counter;
    }

    public boolean isTransfer() {
        return transfer;
    }

    public Status getStatus() {
        return status;
    }
}
