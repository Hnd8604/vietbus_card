package com.buscard.desktop.service;

import com.buscard.common.BusCardClient;
import com.buscard.common.CardConstants;
import com.buscard.common.CardConstants.CardState;
import com.buscard.common.CardConstants.PassType;
import com.buscard.common.CardInfo;
import com.buscard.common.CardStatusException;
import com.buscard.common.TxRecord;
import com.buscard.desktop.net.Api.Trip;
import com.buscard.desktop.net.Api.Tx;
import com.buscard.desktop.net.Api.Card;
import com.buscard.desktop.net.Api.PortalAccount;
import com.buscard.desktop.net.BackendClient;
import com.buscard.desktop.net.BackendRejectedException;
import com.buscard.desktop.net.BackendException;
import com.buscard.desktop.net.OfflineTxQueue.PendingTx;
import com.buscard.desktop.service.CardVerifier.Check;
import com.buscard.desktop.service.CardVerifier.Verdict;
import com.buscard.desktop.service.TransactionService.Outcome;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.function.Supplier;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** Máy bán vé: ví, vé tháng, PIN và lịch sử. */
public class KioskService {

    public static final int PASS_DAYS = 30;

    /** Một lần mua vé tháng đã tính giá, chỉ hợp lệ với đúng trạng thái thẻ đã dùng để tính. */
    public record PassPlan(String cardId, PassType type, int routeId, long price, LocalDate newExpiry, boolean extension,
                           PassType currentType, int currentRoute, LocalDate currentExpiry) {

        /** Vé tháng còn hạn thuộc loại hoặc tuyến khác sẽ bị mất. */
        public boolean needsConfirmation() {
            return !extension && currentExpiry != null;
        }
    }

    public record WalletResult(TxRecord tx, Outcome outcome, boolean lowBalance) {
    }

    public record History(List<Tx> transactions, List<Trip> trips, List<PendingTx> pending) {
    }

    private final BackendClient backend;
    private final CardVerifier verifier;
    private final TransactionService transactions;
    private final CardWorkspace workspace;
    /** Các thẻ có lần nạp gần nhất kết thúc mà không có phản hồi, kèm bộ đếm của thẻ trước lần nạp đó. */
    private final Map<String, Long> unknownTopUps = new ConcurrentHashMap<>();

    public KioskService(BackendClient backend, CardVerifier verifier, TransactionService transactions,
                        CardWorkspace workspace) {
        this.backend = backend;
        this.verifier = verifier;
        this.transactions = transactions;
        this.workspace = workspace;
    }

    public static boolean isLow(CardInfo info) {
        return info.state() == CardState.ACTIVE && info.balance() < TerminalService.LOW_BALANCE;
    }

    /** Xác minh PIN; nếu việc đó khóa thẻ thì báo cho backend. */
    public void verifyPin(BusCardClient client, String pin) {
        verifier.verifyPin(client, pin);
    }

    public WalletResult topUp(BusCardClient client, String amountText, String pin, LocalDateTime now) {
        long amount = Inputs.topUpAmount(amountText);
        Inputs.pin(pin);
        CardInfo info = requireUsable(client);
        if (info.balance() + amount > CardConstants.MAX_BALANCE) {
            throw new ServiceException("Vượt hạn mức số dư của thẻ (" + Money.format(CardConstants.MAX_BALANCE) + ")");
        }
        Long unknown = unknownTopUps.remove(info.cardId());
        if (unknown != null && info.txCounter() > unknown) {
            throw new ServiceException("Lần nạp trước bị gián đoạn nhưng thẻ ĐÃ ghi nhận giao dịch (số dư hiện tại "
                    + Money.format(info.balance()) + "). Kiểm tra số dư và lịch sử trước khi nạp lại.");
        }
        verifyPin(client, pin);
        TxRecord tx;
        try {
            tx = client.topUp(backend.issuer(), amount, now);
        } catch (CardStatusException | BackendException e) {
            throw e; // bị từ chối: chưa cộng tiền
        } catch (RuntimeException e) {
            unknownTopUps.put(info.cardId(), info.txCounter());
            throw new ServiceException("Không rõ thẻ đã được nạp tiền hay chưa (" + Errors.describe(e) + "). Cắm lại "
                    + "thẻ: máy sẽ kiểm tra thẻ trước khi cho nạp lại.", e);
        }
        return new WalletResult(tx, transactions.submit(tx, true), tx.balanceAfter() < TerminalService.LOW_BALANCE);
    }

    /** Tính giá vé tháng ở backend. Chỉ cùng loại trên cùng tuyến mới được gia hạn. */
    public PassPlan planPass(BusCardClient client, PassType type, Integer routeId, LocalDate today) {
        if (type == PassType.SINGLE_ROUTE && routeId == null) {
            throw new ServiceException("Chưa chọn tuyến cho vé tháng");
        }
        Usable usable = requireUsable(client, "Mua vé tháng cần kết nối Backend (Backend ký lệnh mua vé)");
        CardInfo info = usable.info();
        int route = type == PassType.INTERLINE ? 0 : routeId;
        long price = backend.passQuote(type, route, usable.card().category()).price();
        boolean valid = info.hasValidPass(today);
        boolean same = valid && info.passType() == type && (type == PassType.INTERLINE || info.passRoute() == route);
        LocalDate newExpiry = (same ? info.passExpiry() : today).plusDays(PASS_DAYS);
        return new PassPlan(info.cardId(), type, route, price, newExpiry, same,
                valid ? info.passType() : PassType.NONE, valid ? info.passRoute() : 0,
                valid ? info.passExpiry() : null);
    }

    /** {@code confirmed}: hành khách đã đồng ý mất vé tháng hiện tại, nếu kế hoạch yêu cầu. */
    public WalletResult buyPass(BusCardClient client, PassPlan plan, boolean confirmed, String pin, LocalDateTime now) {
        Inputs.pin(pin);
        if (!planPass(client, plan.type(), plan.routeId(), now.toLocalDate()).equals(plan)) {
            throw new ServiceException("Thẻ, vé hoặc giá đã thay đổi, vui lòng xem lại giá vé tháng");
        }
        if (plan.needsConfirmation() && !confirmed) {
            throw new ServiceException("Thẻ còn vé tháng " + Labels.pass(plan.currentType(), plan.currentRoute(),
                    plan.currentExpiry()) + ". Đổi loại vé sẽ mất thời hạn còn lại, cần xác nhận.");
        }
        if (client.getInfo().balance() < plan.price()) {
            throw new ServiceException("Số dư không đủ, vé tháng giá " + Money.format(plan.price()));
        }
        verifyPin(client, pin);
        // Được backend ký, backend kiểm tra giá và hạn dùng: không thể mua vé tháng khi ngoại tuyến.
        TxRecord tx = client.buyPass(backend.issuer(), plan.type(), plan.routeId(), plan.newExpiry(), plan.price(),
                now);
        Outcome outcome = transactions.submit(tx, plan.type(), plan.routeId(), plan.newExpiry(), true);
        return new WalletResult(tx, outcome, tx.balanceAfter() < TerminalService.LOW_BALANCE);
    }

    public void changePin(BusCardClient client, String oldPin, String newPin) {
        Inputs.pin(newPin);
        verifyPin(client, oldPin);
        client.changePin(newPin);
    }

    /** Giao dịch và chuyến đi của thẻ có hồ sơ đã được mở khóa bằng PIN. */
    public History history(BusCardClient client) {
        CardInfo info = client.getInfo();
        if (!workspace.isOpenFor(info.cardId())) {
            throw new ServiceException("Nhập PIN để xem lịch sử của thẻ");
        }
        return withHolder(client, info.cardId(), () -> new History(backend.cardTransactions(info.cardId()),
                backend.trips(info.cardId(), null, null, null, 0, 50).items(),
                transactions.queue().pendingFor(info.cardId())));
    }

    // ------------------------------------------------------------------ tài khoản hành khách (đặc tả 11)

    /** Tài khoản hành khách của chủ thẻ đã nhập PIN, hoặc null nếu chưa có. */
    public PortalAccount portalAccount(BusCardClient client) {
        String cardId = requireOpenProfile(client, "Nhập PIN để xem tài khoản hành khách");
        return withHolder(client, cardId, () -> backend.portalAccount(cardId));
    }

    /** Chủ thẻ đã nhập PIN tự chọn tên đăng nhập và mật khẩu cho cổng hành khách. */
    public PortalAccount createPortalAccount(BusCardClient client, String username, String password, String again) {
        String name = AccountService.username(username);
        String pw = AccountService.newPassword(password, again, name);
        String cardId = requireOpenProfile(client, "Nhập PIN của thẻ trước khi mở tài khoản");
        return withHolder(client, cardId, () -> backend.createPortalAccount(cardId, name, pw));
    }

    /** Hành khách quên mật khẩu: chứng minh bằng thẻ và PIN rồi tự nhập mật khẩu mới. */
    public PortalAccount resetPortalPassword(BusCardClient client, String password, String again) {
        String cardId = requireOpenProfile(client, "Nhập PIN của thẻ trước khi đặt lại mật khẩu");
        PortalAccount account = withHolder(client, cardId, () -> backend.portalAccount(cardId));
        if (account == null) {
            throw new ServiceException("Hành khách chưa có tài khoản");
        }
        String pw = AccountService.newPassword(password, again, account.username());
        return withHolder(client, cardId, () -> backend.resetPortalPassword(cardId, pw));
    }

    private String requireOpenProfile(BusCardClient client, String message) {
        CardInfo info = client.getInfo();
        if (!workspace.isOpenFor(info.cardId())) {
            throw new ServiceException(message);
        }
        return info.cardId();
    }

    /** Đọc dữ liệu cá nhân của thẻ trong phiên chủ thẻ, mở phiên mới nếu phiên cũ đã hết hạn. */
    <T> T withHolder(BusCardClient client, String cardId, Supplier<T> read) {
        verifier.ensureHolderSession(client, cardId);
        try {
            return read.get();
        } catch (BackendRejectedException e) {
            if (e.status() != 403 || !backend.hasHolderSession(cardId)) {
                throw e;
            }
            backend.clearHolderSession();
            verifier.ensureHolderSession(client, cardId);
            return read.get();
        }
    }

    private record Usable(CardInfo info, Card card) {
    }

    private CardInfo requireUsable(BusCardClient client) {
        return requireUsable(client, "Thao tác này cần kết nối Backend").info();
    }

    /** Thao tác tiền cần backend và một thẻ thật, đang hoạt động, không nằm trong danh sách đen. */
    private Usable requireUsable(BusCardClient client, String offlineMessage) {
        CardInfo info = client.getInfo();
        if (info.state() != CardState.ACTIVE) {
            if (info.state() != CardState.INSTALLED) {
                verifier.reportState(client); // ví dụ khóa PIN xảy ra khi đang ngoại tuyến
            }
            throw new ServiceException("Thẻ không hoạt động: " + Labels.state(info, LocalDate.now()));
        }
        Check check = verifier.check(client, info);
        if (!check.online()) {
            throw new ServiceException(offlineMessage);
        }
        if (check.verdict() == Verdict.BLOCKED && "NORMAL".equals(check.card().adminStatus())) {
            // Chỉ trạng thái chip mà backend biết là cũ (ví dụ khóa PIN đã được gỡ): báo trạng thái thật.
            backend.syncCard(info);
            check = verifier.check(client, info);
        }
        if (check.genuine()) {
            transactions.recoverLast(client, info, check.card().lastTxCounter());
        }
        if (!check.ok()) {
            throw new ServiceException(check.message());
        }
        return new Usable(verifier.alignCategory(client, info, check.card()), check.card());
    }

}
