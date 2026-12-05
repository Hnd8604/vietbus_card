package com.buscard.desktop.service;

import com.buscard.common.BusCardClient;
import com.buscard.common.CardConstants.CardState;
import com.buscard.common.CardConstants.Category;
import com.buscard.common.CardConstants.PassType;
import com.buscard.common.CardConstants.RouteMode;
import com.buscard.common.CardConstants.TxType;
import com.buscard.common.RsaKeys;
import com.buscard.common.CardInfo;
import com.buscard.common.CardStatusException;
import com.buscard.common.TxRecord;
import com.buscard.desktop.net.Api.Route;
import com.buscard.desktop.net.Api.Station;
import com.buscard.desktop.net.BackendClient;
import com.buscard.desktop.net.BackendException;
import com.buscard.desktop.service.CardVerifier.Check;
import com.buscard.desktop.service.CardVerifier.Verdict;
import com.buscard.desktop.service.TransactionService.Outcome;
import com.buscard.desktop.service.TransactionService.Status;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

/** Máy quẹt trên xe: quẹt lên, quẹt xuống. */
public class TerminalService {

    public static final long LOW_BALANCE = 20_000;

    /**
     * Tuyến máy quẹt được chạy: mọi tuyến, hoặc chỉ tuyến được gán cho tài khoản (danh sách rỗng khi bản lưu đệm
     * chưa có tuyến đó, để không quẹt nhầm tuyến khác).
     */
    public static List<Route> routesFor(List<Route> all, Integer assignedRouteId) {
        return assignedRouteId == null ? all
                : all.stream().filter(r -> r.routeId() == assignedRouteId).toList();
    }

    /**
     * Những gì máy quẹt hiển thị. {@code balance} chỉ null nếu hoàn toàn không đọc được thẻ.
     * {@code alert} đánh dấu thẻ phải bị chặn (sao chép, trong danh sách đen, không xác định). {@code walletCardId}: thẻ
     * bị từ chối chỉ vì vé tháng của nó thuộc tuyến khác, nên chủ thẻ có thể chọn
     * {@link #tapInWithWallet}; ngược lại là null.
     */
    public record TapResult(boolean accepted, boolean tapIn, boolean alert, String message, Long balance,
                            long charged, boolean passUsed, boolean penalty, boolean lowBalance, boolean online,
                            Outcome outcome, List<String> notes, String walletCardId) {
    }

    private final BackendClient backend;
    private final CardVerifier verifier;
    private final TransactionService transactions;
    private final RouteService routes;

    public TerminalService(BackendClient backend, CardVerifier verifier, TransactionService transactions,
                           RouteService routes) {
        this.backend = backend;
        this.verifier = verifier;
        this.transactions = transactions;
        this.routes = routes;
    }

    public TapResult tapIn(BusCardClient client, Route route, Station station, LocalDateTime now) {
        return tap(client, true, null, route, station, now);
    }

    /**
     * Lên xe bằng ví dù thẻ có vé tháng của tuyến khác, sau khi hành khách đã chọn như vậy cho
     * {@code cardId}. Toàn bộ việc kiểm tra chạy lại; mọi thẻ khác bị từ chối.
     */
    public TapResult tapInWithWallet(BusCardClient client, String cardId, Route route, Station station,
                                     LocalDateTime now) {
        return tap(client, true, cardId, route, station, now);
    }

    public TapResult tapOut(BusCardClient client, Route route, Station station, LocalDateTime now) {
        return tap(client, false, null, route, station, now);
    }

    private TapResult tap(BusCardClient client, boolean tapIn, String walletCardId, Route route, Station station,
                          LocalDateTime now) {
        CardInfo info;
        try {
            info = client.getInfo();
        } catch (RuntimeException e) {
            return denied(tapIn, null, false, false, Errors.describe(e), List.of());
        }
        try {
            if (info.state() != CardState.ACTIVE) {
                return denied(tapIn, info, false, false, info.state() == CardState.INSTALLED
                        ? "Thẻ trắng, chưa được phát hành" : "Thẻ không hoạt động: "
                        + Labels.state(info, now.toLocalDate()), List.of());
            }
            if (walletCardId != null && !walletCardId.equals(info.cardId())) {
                return denied(tapIn, info, false, false, "Thẻ đã đổi, vui lòng quẹt lại", List.of());
            }
            if (!tapIn) {
                String problem = tapOutProblem(info, route);
                if (problem != null) {
                    return denied(false, info, false, false, problem, List.of());
                }
            }
            Check check = verifier.check(client, info);
            // Thẻ hết hạn vẫn có thể đóng chuyến đang đi; không thể bắt đầu chuyến mới.
            boolean expiredButClosing = !tapIn && check.verdict() == Verdict.EXPIRED;
            if (!check.ok() && !expiredButClosing) {
                return refuse(client, info, tapIn, check);
            }
            if (tapIn && info.isExpiredOn(now.toLocalDate())) {
                return denied(true, info, false, check.online(), "Thẻ đã hết hạn từ " + info.cardExpiry(), List.of());
            }
            try {
                // Bản ghi chip đã tạo nhưng chưa ai gửi (ứng dụng chết) được gửi trước, dù trực tuyến hay không.
                transactions.recoverLast(client, info, check.card().lastTxCounter(), check.online());
            } catch (RuntimeException ignored) {
                // Thử lại ở lần tiếp xúc kế tiếp; không được làm chặn hành khách.
            }
            if (tapIn && walletCardId == null && passForOtherRoute(info, route, now)) {
                return refuseOtherRoute(info, check, route, now);
            }
            return tapIn ? boardCard(client, info, check, route, station, now)
                    : closeTrip(client, info, check, route, station, now);
        } catch (CardStatusException e) {
            return denied(tapIn, info, false, false, e.userMessage(), List.of());
        } catch (RuntimeException e) {
            return denied(tapIn, info, false, false, Errors.describe(e), List.of());
        }
    }

    /** Đối tượng ở backend thắng: admin có thể đã đổi nó trước khi chip được cập nhật. */
    private static Category category(CardInfo info, Check check) {
        return check.card() != null && check.card().category() != null ? check.card().category() : info.category();
    }

    private static boolean passForOtherRoute(CardInfo info, Route route, LocalDateTime now) {
        return info.passType() == PassType.SINGLE_ROUTE && info.hasValidPass(now.toLocalDate())
                && info.passRoute() != route.routeId();
    }

    /** Không gửi gì xuống chip: hành khách quyết định trước. */
    private static TapResult refuseOtherRoute(CardInfo info, Check check, Route route, LocalDateTime now) {
        TapResult r = denied(true, info, false, check.online(), "Vé tháng không áp dụng cho tuyến này", List.of(
                "Vé tháng của thẻ: " + Labels.pass(info.passType(), info.passRoute(), info.passExpiry()),
                "Giá lượt tuyến " + route.code() + ": " + Money.format(FareCalculator.boarding(route,
                        category(info, check))) + (route.mode() == RouteMode.DISTANCE ? " trở lên, theo chặng" : "")));
        return new TapResult(false, true, false, r.message(), r.balance(), 0, false, false, r.lowBalance(), r.online(),
                null, r.notes(), info.cardId());
    }

    private static String tapOutProblem(CardInfo info, Route route) {
        if (route.mode() == RouteMode.FLAT) {
            return "Tuyến " + route.code() + " đồng giá, không cần quẹt khi xuống xe";
        }
        if (!info.onBoard()) {
            return "Thẻ chưa quẹt lên xe";
        }
        if (info.tripRoute() != route.routeId()) {
            return "Thẻ đang đi tuyến " + info.tripRoute() + ", không khớp tuyến " + route.code();
        }
        return null;
    }

    private TapResult boardCard(BusCardClient client, CardInfo info, Check check, Route route, Station station,
                                LocalDateTime now) {
        Category category = category(info, check);
        long fare = FareCalculator.boarding(route, category);
        long penalty = 0;
        if (info.onBoard()) {
            Route previous = routes.find(info.tripRoute());
            if (previous == null) {
                return denied(true, info, false, check.online(), "Chuyến trước (tuyến " + info.tripRoute()
                        + ") chưa quẹt xuống và máy chưa có bảng giá tuyến đó", List.of());
            }
            penalty = FareCalculator.penalty(previous, category);
        }
        TxRecord tx;
        try {
            tx = client.tapIn(route.routeId(), station.stationId(), now, fare, penalty, route.mode());
        } catch (CardStatusException e) {
            List<String> notes = new ArrayList<>();
            notes.add("Cần tối thiểu " + Money.format(fare));
            if (penalty > 0) {
                notes.add("Phí quên quẹt xuống chuyến trước: " + Money.format(penalty));
            }
            return denied(true, info, false, check.online(), e.userMessage(), notes);
        }
        List<String> notes = new ArrayList<>();
        notes.add("Tuyến " + route.code() + ", trạm " + station.name());
        if (tx.penaltyApplied()) {
            notes.add("Đã thu phí quên quẹt xuống chuyến trước (tuyến " + info.tripRoute() + "): "
                    + Money.format(penalty));
        }
        if (passForOtherRoute(info, route, now)) {
            notes.add("Vé tháng chỉ dùng cho tuyến " + info.passRoute() + ", lượt này trả bằng số dư");
        }
        if (route.mode() == RouteMode.DISTANCE) {
            notes.add("Nhớ quẹt thẻ khi xuống xe");
        }
        String forged = forged(tx, info, check, TxType.TAP_IN, route, station);
        if (forged != null) {
            return denied(true, info, true, check.online(), forged, List.of());
        }
        return accepted(true, tx, tx.passUsed(), check, notes);
    }

    private TapResult closeTrip(BusCardClient client, CardInfo info, Check check, Route route, Station station,
                                LocalDateTime now) {
        long fare = FareCalculator.distance(route, route.station(info.tripStation()), station, category(info, check));
        TxRecord tx;
        try {
            tx = client.tapOut(route.routeId(), station.stationId(), now, fare);
        } catch (CardStatusException e) {
            return denied(false, info, false, check.online(), e.userMessage(),
                    List.of("Cước chuyến đi: " + Money.format(fare)));
        }
        String forged = forged(tx, info, check, TxType.TAP_OUT, route, station);
        if (forged != null) {
            return denied(false, info, true, check.online(), forged, List.of());
        }
        List<String> notes = new ArrayList<>();
        notes.add("Tuyến " + route.code() + ", trạm xuống " + station.name());
        return accepted(false, tx, tx.passUsed(), check, notes);
    }

    /**
     * Bản ghi trả về cho một lần quẹt phải đúng là bản ghi thẻ này được yêu cầu tạo, ký bằng khóa đã đăng ký của nó
     * (ngoại tuyến cũng vậy: khóa được lưu đệm). Nếu không thì có thứ gì đó giữa máy đọc và thẻ đã trả lời. Null khi là thật.
     */
    private static String forged(TxRecord tx, CardInfo info, Check check, TxType type, Route route, Station station) {
        boolean signed = tx.verify(RsaKeys.fromBase64(check.card().publicKeyX509()));
        boolean expected = tx.cardId().equals(info.cardId()) && tx.counter() == info.txCounter() + 1
                && tx.type() == type && tx.route() == route.routeId() && tx.station() == station.stationId();
        return signed && expected ? null : "Phát hiện gian lận: bản ghi giao dịch không do thẻ đã đăng ký tạo ra"
                + (signed ? " (nội dung không khớp lượt quẹt)" : " (chữ ký RSA sai)");
    }

    private TapResult accepted(boolean tapIn, TxRecord tx, boolean passUsed, Check check, List<String> notes) {
        Outcome outcome = transactions.submit(tx, check.online());
        if (outcome.status() != Status.ACCEPTED) {
            notes.add(outcome.message());
        }
        return new TapResult(true, tapIn, false, check.message(), tx.balanceAfter(), tx.amount(), passUsed,
                tx.penaltyApplied(), tx.balanceAfter() < LOW_BALANCE, check.online(), outcome, List.copyOf(notes), null);
    }

    private TapResult refuse(BusCardClient client, CardInfo info, boolean tapIn, Check check) {
        boolean alert = switch (check.verdict()) {
            case UNKNOWN, CLONE, ROLLBACK, BLACKLISTED -> true;
            default -> false;
        };
        List<String> notes = new ArrayList<>();
        if (check.verdict() == Verdict.ROLLBACK && check.online()) {
            notes.add(reportFraud(client, info, check));
        }
        if ((check.verdict() == Verdict.BLACKLISTED || check.verdict() == Verdict.ROLLBACK) && check.online()) {
            try {
                client.setStatus(backend.issuer(), CardState.LOCKED);
                notes.add("Đã khóa chip của thẻ theo lệnh nhà phát hành");
            } catch (BackendException | CardStatusException e) {
                notes.add("Chưa khóa được chip: " + Errors.describe(e));
            }
        }
        return denied(tapIn, info, alert, check.online(), check.message(), notes);
    }

    /**
     * Chứng minh với backend, bằng chữ ký của chính thẻ trên một chuỗi thử thách mới của backend, rằng bộ đếm của nó đang tụt sau:
     * backend đưa thẻ vào danh sách đen, và máy quẹt sau đó có thể khóa chip.
     */
    private String reportFraud(BusCardClient client, CardInfo info, Check check) {
        try {
            byte[] challenge = backend.cardChallenge(info.cardId());
            long counter = client.getInfo().txCounter(); // bộ đếm mà thẻ dùng để ký
            byte[] signature = client.internalAuth(challenge);
            backend.fraudReport(info.cardId(), challenge, signature, counter, check.message());
            return "Đã báo gian lận về Backend, thẻ vào danh sách đen";
        } catch (BackendException | CardStatusException e) {
            return "Chưa báo được gian lận về Backend: " + Errors.describe(e);
        }
    }

    private static TapResult denied(boolean tapIn, CardInfo info, boolean alert, boolean online, String message,
                                    List<String> notes) {
        Long balance = info == null || info.state() == CardState.INSTALLED ? null : info.balance();
        return new TapResult(false, tapIn, alert, message, balance, 0, false, false,
                balance != null && balance < LOW_BALANCE, online, null, List.copyOf(notes), null);
    }
}
