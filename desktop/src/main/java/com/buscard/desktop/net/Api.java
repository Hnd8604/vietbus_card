package com.buscard.desktop.net;

import com.buscard.common.CardConstants.CardState;
import com.buscard.common.CardConstants.Category;
import com.buscard.common.CardConstants.LockReason;
import com.buscard.common.CardConstants.PassType;
import com.buscard.common.CardConstants.RouteMode;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

/** Các dạng JSON trong {@code docs/API.md}. Mốc thời gian chỉ để hiển thị thì giữ dạng chuỗi. */
public final class Api {

    private Api() {
    }

    public enum Role {
        ADMIN("Quản trị"), KIOSK("Máy bán vé"), TERMINAL("Máy quẹt"), PASSENGER("Hành khách");

        public final String label;

        Role(String label) {
            this.label = label;
        }

        /** Vai trò nhân viên vận hành (không phải hành khách). */
        public boolean isStaff() {
            return this != PASSENGER;
        }

        @Override
        public String toString() {
            return label;
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Page<T>(List<T> items, long total) {
    }

    /** {@code routeId}: tuyến được gán của máy quẹt (null là mọi tuyến); {@code passengerId}: chỉ với hành khách. */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Login(String token, String username, Role role, String expiresAt, String fullName,
                        boolean mustChangePassword, Integer routeId, Long passengerId) {

        public Login(String token, String username, Role role, String expiresAt) {
            this(token, username, role, expiresAt, null, false, null, null);
        }

        public Login passwordChanged() {
            return new Login(token, username, role, expiresAt, fullName, false, routeId, passengerId);
        }

        /** Tên hiển thị: họ tên nếu có, không thì tên đăng nhập. */
        public String displayName() {
            return fullName == null || fullName.isBlank() ? username : fullName;
        }
    }

    /** Tài khoản do Admin quản lý; không bao giờ có mật khẩu. */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record User(String username, String fullName, Role role, boolean enabled, boolean mustChangePassword,
                       Integer routeId, Long passengerId, String createdAt, String updatedAt) {
    }

    /** Tài khoản hành khách của chủ thẻ, xem tại quầy. */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record PortalAccount(String username, boolean enabled, String createdAt) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record PortalCard(String cardId, String status, String statusReason, Category category,
                             LocalDate cardExpiry, long balance, boolean lowBalance, String balanceAsOf,
                             PassType passType, Integer passRoute, String passRouteCode, LocalDate passExpiry,
                             boolean passActive, String replacedBy, boolean canReportLost) {
        @Override
        public String toString() {
            return cardId;
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record PortalMe(String username, String fullName, Long passengerId, Category category,
                           List<PortalCard> cards) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record PortalTx(long txCounter, String txType, long amount, long balanceAfter, int routeId,
                           String routeCode, int stationId, String stationName, String txTime) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Passenger(Long id, String fullName, LocalDate dateOfBirth, String phone, Category category,
                            boolean hasPhoto, String createdAt, String updatedAt) {
        @Override
        public String toString() {
            return fullName + " (#" + id + ", " + category.label + ")";
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record TransferPass(PassType passType, Integer passRoute, LocalDate passExpiry) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Card(String cardId, Long passengerId, String passengerName, String publicKeyX509,
                       CardState state, LockReason lockReason, String adminStatus, String status,
                       String statusReason, Category category, LocalDate cardExpiry, long balance,
                       PassType passType, Integer passRoute, LocalDate passExpiry, long lastTxCounter,
                       boolean blacklisted, String replacedBy, String replaces, long pendingTransfer,
                       TransferPass transferPass, String issuedAt, String updatedAt,
                       boolean categoryPendingOnChip) {

        public Card withLastTxCounter(long counter) {
            return new Card(cardId, passengerId, passengerName, publicKeyX509, state, lockReason, adminStatus, status,
                    statusReason, category, cardExpiry, balance, passType, passRoute, passExpiry, counter, blacklisted,
                    replacedBy, replaces, pendingTransfer, transferPass, issuedAt, updatedAt, categoryPendingOnChip);
        }

        /** Bản sao giữ trên máy quẹt: không có dữ liệu hành khách. */
        public Card withoutPassenger() {
            return new Card(cardId, null, null, publicKeyX509, state, lockReason, adminStatus, status, statusReason,
                    category, cardExpiry, balance, passType, passRoute, passExpiry, lastTxCounter, blacklisted,
                    replacedBy, replaces, pendingTransfer, transferPass, issuedAt, updatedAt, categoryPendingOnChip);
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record BlacklistEntry(String cardId, String reason, String source, String createdBy, String createdAt) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Tx(Long id, String cardId, long txCounter, String txType, long amount, long balanceAfter,
                     int routeId, int stationId, String txTime, int flags, boolean verified, String anomaly,
                     String recordedAt) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Trip(Long id, String cardId, int routeId, String routeCode, Integer boardStation,
                       String boardStationName, String boardTime, Integer alightStation, String alightStationName,
                       String alightTime, Integer stops, Long fare, Long penalty, boolean passUsed, String status) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Ridership(LocalDate date, int routeId, String routeCode, long rides, long passRides) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Revenue(LocalDate date, int routeId, String routeCode, long fareRevenue, long penaltyRevenue,
                          long passRevenue) {
        public long total() {
            return fareRevenue + penaltyRevenue + passRevenue;
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Summary(long rides, long passRides, long fareRevenue, long penaltyRevenue, long passRevenue,
                          long topUpTotal, long activeCards, long blacklistedCards, long anomalies) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record AuditLog(Long id, String time, String username, String role, String action, String target,
                           String detail, boolean success) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Station(int stationId, int sequenceOrder, String name) {
        @Override
        public String toString() {
            return name + " (#" + stationId + ")";
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Route(int routeId, String code, String name, RouteMode mode, long baseFare, long farePerStation,
                        long maxFare, long monthlyPassPrice, List<Station> stations) {
        @Override
        public String toString() {
            return name;
        }

        /** Trạm trên tuyến này, hoặc null. */
        public Station station(int stationId) {
            return stations == null ? null
                    : stations.stream().filter(s -> s.stationId() == stationId).findFirst().orElse(null);
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record PassQuote(PassType type, Integer routeId, Category category, long price) {
    }

    /** Danh sách đen lưu đệm cùng thời điểm tải về. */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record BlacklistSnapshot(LocalDateTime downloadedAt, List<BlacklistEntry> entries) {
    }
}
