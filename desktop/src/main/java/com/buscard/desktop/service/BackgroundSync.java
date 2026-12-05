package com.buscard.desktop.service;

import com.buscard.desktop.net.BackendClient;
import com.buscard.desktop.net.BackendException;
import com.buscard.desktop.net.LocalCache;
import com.buscard.desktop.net.LocalStorageException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/** Định kỳ gửi hàng đợi ngoại tuyến và làm mới danh sách đen và tuyến. */
public class BackgroundSync implements AutoCloseable {

    /** {@code problem} là null khi mọi thứ suôn sẻ. */
    public record State(boolean online, boolean loggedIn, int pending, int rejected, int accepted, String problem) {
    }

    private final BackendClient backend;
    private final LocalCache cache;
    private final TransactionService transactions;
    private final BlacklistService blacklist;
    private final RouteService routes;
    private final ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "background-sync");
        t.setDaemon(true);
        return t;
    });
    private volatile Consumer<State> listener = s -> { };

    public BackgroundSync(BackendClient backend, TransactionService transactions, BlacklistService blacklist,
                          RouteService routes, LocalCache cache) {
        this.cache = cache;
        this.backend = backend;
        this.transactions = transactions;
        this.blacklist = blacklist;
        this.routes = routes;
    }

    public void setListener(Consumer<State> listener) {
        this.listener = listener;
    }

    public void start(long periodMillis) {
        timer.scheduleWithFixedDelay(this::runOnce, 0, periodMillis, TimeUnit.MILLISECONDS);
    }

    public void runSoon() {
        timer.execute(this::runOnce);
    }

    public State runOnce() {
        int accepted = 0;
        String problem = null;
        boolean online = backend.isOnline();
        try {
            // tài khoản hành khách hoặc đang phải đổi mật khẩu không có quyền gọi các API đồng bộ
            if (online && backend.canSync()) {
                accepted = transactions.syncAll().accepted();
                blacklist.refresh();
                routes.refresh();
            }
        } catch (BackendException | LocalStorageException e) {
            problem = e.getMessage();
        } catch (RuntimeException e) {
            problem = Errors.describe(e); // giữ cho timer tiếp tục chạy
        }
        State state = new State(online, backend.isLoggedIn(), 0, 0, accepted, problem);
        try {
            state = new State(online, backend.isLoggedIn(), transactions.queue().size(),
                    transactions.queue().rejected().size(), accepted,
                    problem != null ? problem : warnings());
        } catch (LocalStorageException e) {
            state = new State(online, backend.isLoggedIn(), 0, 0, accepted, e.getMessage());
        }
        listener.accept(state);
        return state;
    }

    private String warnings() {
        List<String> all = new ArrayList<>(transactions.queue().warnings());
        all.addAll(cache.warnings());
        return all.isEmpty() ? null : String.join("; ", all);
    }

    @Override
    public void close() {
        timer.shutdownNow();
    }
}
