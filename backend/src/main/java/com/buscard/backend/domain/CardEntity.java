package com.buscard.backend.domain;

import com.buscard.common.CardConstants.CardState;
import com.buscard.common.CardConstants.Category;
import com.buscard.common.CardConstants.LockReason;
import com.buscard.common.CardConstants.PassType;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.time.LocalDate;
import org.hibernate.annotations.ColumnDefault;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

/** Server-side registry record for an issued VietBus smart card. */
@Entity
@Table(name = "cards")
public class CardEntity {

    @Id
    @Column(name = "card_id", length = 16)
    private String cardId;

    @Column(name = "public_key_x509", nullable = false, columnDefinition = "TEXT")
    private String publicKeyX509;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private CardState state;

    @Enumerated(EnumType.STRING)
    @Column(name = "lock_reason", nullable = false, length = 20)
    private LockReason lockReason;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private Category category;

    @Column(name = "card_expiry", nullable = false)
    private LocalDate cardExpiry;

    @Column(nullable = false)
    private long balance;

    @Enumerated(EnumType.STRING)
    @Column(name = "pass_type", nullable = false, length = 20)
    private PassType passType;

    @Column(name = "pass_route", nullable = false)
    private int passRoute;

    @Column(name = "pass_expiry")
    private LocalDate passExpiry;

    @Column(name = "last_tx_counter", nullable = false)
    private long lastTxCounter;

    /** SHA-256 of the DER public key; unique so two cards can never share a key. Null only for legacy duplicates. */
    @Column(name = "public_key_hash", length = 64, unique = true)
    private String publicKeyHash;

    @Column(name = "passenger_id")
    private Long passengerId;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @ColumnDefault("'NORMAL'")
    @Column(name = "admin_status", nullable = false, length = 20)
    private AdminStatus adminStatus = AdminStatus.NORMAL;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "status_before_lost", length = 20)
    private AdminStatus statusBeforeLost;

    @Column(name = "admin_reason", length = 255)
    private String adminReason;

    @Column(name = "replaced_by", length = 16)
    private String replacedBy;

    @Column(name = "replaces", length = 16)
    private String replaces;

    /** Reconciled balance of the replaced card still to be loaded onto this one. */
    @ColumnDefault("0")
    @Column(name = "pending_transfer", nullable = false)
    private long pendingTransfer;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "transfer_pass_type", length = 20)
    private PassType transferPassType;

    @Column(name = "transfer_pass_route")
    private Integer transferPassRoute;

    @Column(name = "transfer_pass_expiry")
    private LocalDate transferPassExpiry;

    /** The backend category changed and the chip has not been updated yet. */
    @ColumnDefault("false")
    @Column(name = "category_pending_on_chip", nullable = false)
    private boolean categoryPendingOnChip;

    @Column(name = "issued_at", nullable = false)
    private Instant issuedAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    protected CardEntity() {
    }

    public CardEntity(String cardId, String publicKeyX509, CardState state, LockReason lockReason,
                      Category category, LocalDate cardExpiry, Instant now) {
        this.cardId = cardId;
        this.publicKeyX509 = publicKeyX509;
        this.state = state;
        this.lockReason = lockReason;
        this.category = category;
        this.cardExpiry = cardExpiry;
        this.balance = 0;
        this.passType = PassType.NONE;
        this.passRoute = 0;
        this.lastTxCounter = 0;
        this.issuedAt = now;
        this.updatedAt = now;
    }

    public String getCardId() {
        return cardId;
    }

    public String getPublicKeyX509() {
        return publicKeyX509;
    }

    public CardState getState() {
        return state;
    }

    public void setState(CardState state) {
        this.state = state;
    }

    public LockReason getLockReason() {
        return lockReason;
    }

    public void setLockReason(LockReason lockReason) {
        this.lockReason = lockReason;
    }

    public Category getCategory() {
        return category;
    }

    public void setCategory(Category category) {
        this.category = category;
    }

    public LocalDate getCardExpiry() {
        return cardExpiry;
    }

    public void setCardExpiry(LocalDate cardExpiry) {
        this.cardExpiry = cardExpiry;
    }

    public long getBalance() {
        return balance;
    }

    public void setBalance(long balance) {
        this.balance = balance;
    }

    public PassType getPassType() {
        return passType;
    }

    public void setPassType(PassType passType) {
        this.passType = passType;
    }

    public int getPassRoute() {
        return passRoute;
    }

    public void setPassRoute(int passRoute) {
        this.passRoute = passRoute;
    }

    public LocalDate getPassExpiry() {
        return passExpiry;
    }

    public void setPassExpiry(LocalDate passExpiry) {
        this.passExpiry = passExpiry;
    }

    public long getLastTxCounter() {
        return lastTxCounter;
    }

    public void setLastTxCounter(long lastTxCounter) {
        this.lastTxCounter = lastTxCounter;
    }

    public Instant getIssuedAt() {
        return issuedAt;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }

    public void setUpdatedAt(Instant updatedAt) {
        this.updatedAt = updatedAt;
    }

    public String getPublicKeyHash() {
        return publicKeyHash;
    }

    public void setPublicKeyHash(String publicKeyHash) {
        this.publicKeyHash = publicKeyHash;
    }

    public Long getPassengerId() {
        return passengerId;
    }

    public void setPassengerId(Long passengerId) {
        this.passengerId = passengerId;
    }

    public AdminStatus getAdminStatus() {
        return adminStatus;
    }

    public void setAdminStatus(AdminStatus adminStatus) {
        this.adminStatus = adminStatus;
    }

    public AdminStatus getStatusBeforeLost() {
        return statusBeforeLost;
    }

    public void setStatusBeforeLost(AdminStatus statusBeforeLost) {
        this.statusBeforeLost = statusBeforeLost;
    }

    public String getAdminReason() {
        return adminReason;
    }

    public void setAdminReason(String adminReason) {
        this.adminReason = adminReason;
    }

    public String getReplacedBy() {
        return replacedBy;
    }

    public void setReplacedBy(String replacedBy) {
        this.replacedBy = replacedBy;
    }

    public String getReplaces() {
        return replaces;
    }

    public void setReplaces(String replaces) {
        this.replaces = replaces;
    }

    public long getPendingTransfer() {
        return pendingTransfer;
    }

    public void setPendingTransfer(long pendingTransfer) {
        this.pendingTransfer = pendingTransfer;
    }

    public PassType getTransferPassType() {
        return transferPassType;
    }

    public void setTransferPassType(PassType transferPassType) {
        this.transferPassType = transferPassType;
    }

    public Integer getTransferPassRoute() {
        return transferPassRoute;
    }

    public void setTransferPassRoute(Integer transferPassRoute) {
        this.transferPassRoute = transferPassRoute;
    }

    public LocalDate getTransferPassExpiry() {
        return transferPassExpiry;
    }

    public void setTransferPassExpiry(LocalDate transferPassExpiry) {
        this.transferPassExpiry = transferPassExpiry;
    }

    public boolean isCategoryPendingOnChip() {
        return categoryPendingOnChip;
    }

    public void setCategoryPendingOnChip(boolean categoryPendingOnChip) {
        this.categoryPendingOnChip = categoryPendingOnChip;
    }
}
