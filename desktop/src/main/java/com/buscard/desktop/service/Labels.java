package com.buscard.desktop.service;

import com.buscard.common.CardConstants.CardState;
import com.buscard.common.CardConstants.LockReason;
import com.buscard.common.CardConstants.PassType;
import com.buscard.common.CardInfo;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.Map;
import java.util.stream.Collectors;

/** Vietnamese labels for codes used by the chip and the backend. */
public final class Labels {

    private static final Map<String, String> CODES = Map.ofEntries(
            Map.entry("NOT_ACTIVATED", "Chưa kích hoạt"), Map.entry("ACTIVE", "Hoạt động"),
            Map.entry("EXPIRED", "Hết hạn"), Map.entry("LOCKED", "Bị khóa"), Map.entry("LOST", "Báo mất"),
            Map.entry("REVOKED", "Đã thu hồi"), Map.entry("REPLACED", "Đã cấp lại"), Map.entry("NORMAL", "Bình thường"),
            Map.entry("MANUAL", "Thủ công"), Map.entry("FRAUD", "Gian lận"),
            Map.entry("TOP_UP", "Nạp tiền"), Map.entry("TAP_IN", "Lên xe"), Map.entry("TAP_OUT", "Xuống xe"),
            Map.entry("BUY_PASS", "Mua vé tháng"),
            Map.entry("COMPLETED", "Hoàn thành"), Map.entry("OPEN", "Đang đi"),
            Map.entry("UNCLOSED", "Quên quẹt xuống"),
            Map.entry("BALANCE_MISMATCH", "Lệch số dư"), Map.entry("COUNTER_GAP", "Thiếu giao dịch trước"),
            Map.entry("COUNTER_GAP_STALE", "Thiếu giao dịch trước quá 72 giờ"),
            Map.entry("BLACKLISTED_CARD", "Thẻ trong danh sách đen"), Map.entry("FUTURE_TIME", "Thời gian tương lai"),
            Map.entry("UNAUTHORIZED_TOP_UP", "Nạp tiền không được cấp phép"),
            Map.entry("UNAUTHORIZED_PASS", "Vé tháng không được cấp phép"),
            Map.entry("FARE_MISMATCH", "Sai giá vé"), Map.entry("PASS_NOT_FOUND", "Không có vé tháng đã đối soát"),
            Map.entry("PASS_PRICE_MISMATCH", "Sai giá vé tháng"),
            Map.entry("UNKNOWN_STOP", "Tuyến/trạm không tồn tại"),
            Map.entry("TIME_REGRESSION", "Thời gian lùi quá 24 giờ"));

    private Labels() {
    }

    public static String code(String code) {
        return code == null ? "" : CODES.getOrDefault(code, code);
    }

    /** Comma-separated anomaly codes. */
    public static String anomaly(String codes) {
        return codes == null ? "" : Arrays.stream(codes.split(",")).map(String::trim).map(Labels::code)
                .collect(Collectors.joining(", "));
    }

    public static String state(CardState state) {
        return state == null ? "" : switch (state) {
            case INSTALLED -> "Thẻ trắng";
            case PERSONALIZED -> "Chưa kích hoạt";
            case ACTIVE -> "Hoạt động";
            case LOCKED -> "Bị khóa";
            case REVOKED -> "Đã thu hồi";
        };
    }

    /** Chip state as a passenger should read it: an ACTIVE chip past its expiry date is expired. */
    public static String state(CardInfo info, LocalDate today) {
        if (info.state() == CardState.ACTIVE && info.isExpiredOn(today)) {
            return "Hết hạn";
        }
        return info.state() == CardState.LOCKED && info.lockReason() == LockReason.PIN ? "Khóa do sai PIN"
                : state(info.state());
    }

    public static String passType(PassType type) {
        return type == null ? "" : switch (type) {
            case NONE -> "Không có";
            case SINGLE_ROUTE -> "Một tuyến";
            case INTERLINE -> "Liên tuyến";
        };
    }

    public static String pass(PassType type, Integer route, LocalDate expiry) {
        if (type == null || type == PassType.NONE || expiry == null) {
            return "Không có";
        }
        return (type == PassType.INTERLINE ? "Liên tuyến" : "Tuyến " + route) + ", đến " + expiry;
    }

    /** ISO timestamp without seconds, for narrow columns. */
    public static String minute(String iso) {
        String t = time(iso);
        return t.length() > 16 ? t.substring(0, 16) : t;
    }

    /** ISO timestamp for tables. */
    public static String time(String iso) {
        return iso == null ? "" : iso.replace('T', ' ').replaceAll("\\.\\d+$", "");
    }
}
