package com.buscard.backend.domain;

import com.buscard.common.CardConstants.TxType;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import org.hibernate.annotations.ColumnDefault;

/** Giao dịch đã xác minh có chữ ký thẻ, lưu lại để kiểm toán và đối soát. */
@Entity
@Table(name = "transactions", uniqueConstraints = {
        @UniqueConstraint(name = "uk_tx_card_counter", columnNames = {"card_id", "tx_counter"})
})
public class TransactionEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "card_id", nullable = false, length = 16)
    private String cardId;

    @Column(name = "tx_counter", nullable = false)
    private long txCounter;

    @Enumerated(EnumType.STRING)
    @Column(name = "tx_type", nullable = false, length = 20)
    private TxType txType;

    @Column(nullable = false)
    private long amount;

    @Column(name = "balance_after", nullable = false)
    private long balanceAfter;

    @Column(name = "route_id", nullable = false)
    private int routeId;

    @Column(name = "station_id", nullable = false)
    private int stationId;

    @Column(name = "tx_time", nullable = false)
    private LocalDateTime txTime;

    @Column(nullable = false)
    private int flags;

    @Column(name = "raw_hex", nullable = false, length = 80)
    private String rawHex;

    @Column(name = "signature_base64", nullable = false, columnDefinition = "TEXT")
    private String signatureBase64;

    @Column(nullable = false)
    private boolean verified;

    @Column(name = "recorded_at", nullable = false)
    private Instant recordedAt;

    /** Null hoặc danh sách mã bất thường cách nhau bằng dấu phẩy. */
    @Column(length = 160)
    private String anomaly;

    /** TOP_UP chuyển số dư của thẻ bị thay thế; không phải tiền mới. */
    @ColumnDefault("false")
    @Column(name = "is_transfer", nullable = false)
    private boolean transfer;

    /** Phần tiền vé trong {@code amount}; null cho đến khi đã dựng chuyến đi cho thẻ này. */
    @Column(name = "fare_part")
    private Long farePart;

    @Column(name = "penalty_part")
    private Long penaltyPart;

    /** Tuyến của chuyến quên quẹt xuống mà khoản phạt thuộc về. */
    @Column(name = "penalty_route_id")
    private Integer penaltyRouteId;

    @Column(name = "penalty_trip_id")
    private Long penaltyTripId;

    /** BUY_PASS: hạn dùng mà máy khai (không được ký). */
    @Column(name = "pass_claim")
    private LocalDate passClaim;

    /** BUY_PASS: giá ít nhất bằng giá backend tại thời điểm ghi nhận; null với bản ghi lưu trước khi có trường này. */
    @Column(name = "pass_paid")
    private Boolean passPaid;

    /** BUY_PASS: cấp lại miễn phí vé tháng của thẻ bị thay thế. */
    @ColumnDefault("false")
    @Column(name = "pass_transfer", nullable = false)
    private boolean passTransfer;

    /** BUY_PASS: đã khớp với phiếu vé tháng, nên {@code passClaim} là hạn dùng do bên phát hành ký. */
    @ColumnDefault("false")
    @Column(name = "pass_signed", nullable = false)
    private boolean passSigned;

    /** TAP_IN/TAP_OUT: số tiền đã được so với giá vé backend (làm một lần, khi không thiếu bản ghi nào trước đó). */
    @ColumnDefault("false")
    @Column(name = "fare_checked", nullable = false)
    private boolean fareChecked;

    /** Căn cứ của lần đánh giá giá vé gần nhất; sẽ đánh giá lại khi căn cứ này đổi. Null: chưa đánh giá. */
    @Column(name = "fare_context", length = 120)
    private String fareContext;

    protected TransactionEntity() {
    }

    public TransactionEntity(String cardId, long txCounter, TxType txType, long amount, long balanceAfter,
                             int routeId, int stationId, LocalDateTime txTime, int flags,
                             String rawHex, String signatureBase64, boolean verified, Instant recordedAt) {
        this.cardId = cardId;
        this.txCounter = txCounter;
        this.txType = txType;
        this.amount = amount;
        this.balanceAfter = balanceAfter;
        this.routeId = routeId;
        this.stationId = stationId;
        this.txTime = txTime;
        this.flags = flags;
        this.rawHex = rawHex;
        this.signatureBase64 = signatureBase64;
        this.verified = verified;
        this.recordedAt = recordedAt;
    }

    public Long getId() {
        return id;
    }

    public String getCardId() {
        return cardId;
    }

    public long getTxCounter() {
        return txCounter;
    }

    public TxType getTxType() {
        return txType;
    }

    public long getAmount() {
        return amount;
    }

    public long getBalanceAfter() {
        return balanceAfter;
    }

    public int getRouteId() {
        return routeId;
    }

    public int getStationId() {
        return stationId;
    }

    public LocalDateTime getTxTime() {
        return txTime;
    }

    public int getFlags() {
        return flags;
    }

    public String getRawHex() {
        return rawHex;
    }

    public String getSignatureBase64() {
        return signatureBase64;
    }

    public boolean isVerified() {
        return verified;
    }

    public Instant getRecordedAt() {
        return recordedAt;
    }

    public String getAnomaly() {
        return anomaly;
    }

    public void setAnomaly(String anomaly) {
        this.anomaly = anomaly;
    }

    public boolean isTransfer() {
        return transfer;
    }

    public void setTransfer(boolean transfer) {
        this.transfer = transfer;
    }

    public Long getFarePart() {
        return farePart;
    }

    public void setFarePart(Long farePart) {
        this.farePart = farePart;
    }

    public Long getPenaltyPart() {
        return penaltyPart;
    }

    public void setPenaltyPart(Long penaltyPart) {
        this.penaltyPart = penaltyPart;
    }

    public Integer getPenaltyRouteId() {
        return penaltyRouteId;
    }

    public void setPenaltyRouteId(Integer penaltyRouteId) {
        this.penaltyRouteId = penaltyRouteId;
    }

    public Long getPenaltyTripId() {
        return penaltyTripId;
    }

    public void setPenaltyTripId(Long penaltyTripId) {
        this.penaltyTripId = penaltyTripId;
    }

    public LocalDate getPassClaim() {
        return passClaim;
    }

    public Boolean getPassPaid() {
        return passPaid;
    }

    public boolean isPassTransfer() {
        return passTransfer;
    }

    public void setPassPurchase(LocalDate claim, Boolean paid, boolean transfer) {
        this.passClaim = claim;
        this.passPaid = paid;
        this.passTransfer = transfer;
    }

    public boolean isPassSigned() {
        return passSigned;
    }

    public void setPassSigned(boolean passSigned) {
        this.passSigned = passSigned;
    }

    public boolean isFareChecked() {
        return fareChecked;
    }

    public void setFareChecked(boolean fareChecked) {
        this.fareChecked = fareChecked;
    }

    public String getFareContext() {
        return fareContext;
    }

    public void setFareContext(String fareContext) {
        this.fareContext = fareContext;
    }
}
