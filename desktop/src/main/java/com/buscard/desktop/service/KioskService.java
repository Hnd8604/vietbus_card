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

/** Ticket machine: wallet, monthly pass, PIN and history. */
public class KioskService {

    public static final int PASS_DAYS = 30;

    /** A priced pass purchase, valid for the exact card state it was computed from. */
    public record PassPlan(String cardId, PassType type, int routeId, long price, LocalDate newExpiry, boolean extension,
                           PassType currentType, int currentRoute, LocalDate currentExpiry) {

        /** A still-valid pass of another type or route would be lost. */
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
    /** Cards whose last top-up ended without an answer, with their counter before it. */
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

    /** Verifies the PIN; if that blocks the card, the backend is told. */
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
            throw e; // refused: nothing was credited
        } catch (RuntimeException e) {
            unknownTopUps.put(info.cardId(), info.txCounter());
            throw new ServiceException("Không rõ thẻ đã được nạp tiền hay chưa (" + Errors.describe(e) + "). Cắm lại "
                    + "thẻ: máy sẽ kiểm tra thẻ trước khi cho nạp lại.", e);
        }
        return new WalletResult(tx, transactions.submit(tx, true), tx.balanceAfter() < TerminalService.LOW_BALANCE);
    }

    /** Prices a pass at the backend. Only the same type on the same route is extended. */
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

    /** {@code confirmed}: the passenger agreed to lose the current pass, if the plan says so. */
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
        // Signed by the backend, which checks price and expiry: a pass cannot be bought offline.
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

    /** Transactions and trips of the card whose profile is unlocked with the PIN. */
    public History history(BusCardClient client) {
        CardInfo info = client.getInfo();
        if (!workspace.isOpenFor(info.cardId())) {
            throw new ServiceException("Nhập PIN để xem lịch sử của thẻ");
        }
        return withHolder(client, info.cardId(), () -> new History(backend.cardTransactions(info.cardId()),
                backend.trips(info.cardId(), null, null, null, 0, 50).items(),
                transactions.queue().pendingFor(info.cardId())));
    }

    /** Runs a read of the card's personal data in a cardholder session, opening a new one if it expired. */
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

    /** Money operations need the backend and a genuine, active, non-blacklisted card. */
    private Usable requireUsable(BusCardClient client, String offlineMessage) {
        CardInfo info = client.getInfo();
        if (info.state() != CardState.ACTIVE) {
            if (info.state() != CardState.INSTALLED) {
                verifier.reportState(client); // e.g. a PIN lock that happened while offline
            }
            throw new ServiceException("Thẻ không hoạt động: " + Labels.state(info, LocalDate.now()));
        }
        Check check = verifier.check(client, info);
        if (!check.online()) {
            throw new ServiceException(offlineMessage);
        }
        if (check.verdict() == Verdict.BLOCKED && "NORMAL".equals(check.card().adminStatus())) {
            // Only the chip state known to the backend is stale (e.g. PIN lock lifted): report the real one.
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
