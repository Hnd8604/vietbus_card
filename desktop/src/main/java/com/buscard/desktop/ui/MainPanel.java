package com.buscard.desktop.ui;

import com.buscard.desktop.AppContext;
import com.buscard.desktop.net.Api.Role;
import com.buscard.desktop.net.Api.Route;
import com.buscard.desktop.net.LocalStorageException;
import com.buscard.desktop.service.BackgroundSync;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Font;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import javax.swing.BorderFactory;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JTabbedPane;
import javax.swing.SwingConstants;
import javax.swing.SwingUtilities;

/** Mọi thứ sau khi đăng nhập: khe thẻ ở trên, các tab của vai trò, thanh trạng thái. */
public final class MainPanel extends JPanel {

    private final AppContext app;
    private final Role role;
    private final boolean offline;
    private final JTabbedPane tabs = new JTabbedPane(SwingConstants.LEFT, JTabbedPane.SCROLL_TAB_LAYOUT);
    private final Map<Component, Runnable> loaders = new LinkedHashMap<>();
    private final JLabel status = new JLabel("Đang kiểm tra Backend...");
    private final JLabel queueStatus = new JLabel(" ");
    private final JLabel problem = new JLabel(" ");

    private KioskPanel kiosk;
    private TerminalPanel terminal;
    private ReportPanel reports;
    private TripPanel trips;
    private AdminCardPanel adminCards;
    private MonitorPanel monitor;

    /** {@code onLogin} mở form đăng nhập, {@code onLogout} rời màn hình này. */
    public MainPanel(AppContext app, Role role, boolean offline, Runnable onLogin, Runnable onLogout) {
        super(new BorderLayout());
        this.app = app;
        this.role = role;
        this.offline = offline;
        setBackground(UiTheme.BG_CANVAS);
        if (role.isStaff()) {
            add(new CardSlotPanel(app.slots), BorderLayout.NORTH); // hành khách không dùng đầu đọc thẻ
        }

        tabs.setFont(UiTheme.font(Font.BOLD, 13));
        buildTabs();
        tabs.addChangeListener(e -> loadSelected());
        add(tabs, BorderLayout.CENTER);

        JPanel footer = UiTheme.row(status, queueStatus,
                UiTheme.button("Đồng bộ ngay", () -> {
                    app.sync.runSoon();
                    loadSelected();
                }),
                offline ? UiTheme.button("Đăng nhập", onLogin) : UiTheme.button("Đổi mật khẩu",
                        () -> PasswordFlow.run(this, app, null, changed -> { })),
                offline ? new JLabel() : UiTheme.button("Đăng xuất", onLogout), problem);
        footer.setOpaque(true);
        footer.setBackground(Color.WHITE);
        footer.setBorder(BorderFactory.createMatteBorder(1, 0, 0, 0, UiTheme.BORDER_SUBTLE));
        status.setFont(UiTheme.font(Font.BOLD, 12));
        queueStatus.setFont(UiTheme.font(Font.BOLD, 12));
        problem.setForeground(UiTheme.DANGER);
        add(footer, BorderLayout.SOUTH);

        app.queue.addListener(() -> SwingUtilities.invokeLater(this::showQueue));
        if (monitor != null) {
            app.slots.setApduLogger(monitor::appendLog);
        }
        if (role.isStaff()) {
            showRoutes(app.routes.cached());
            Async.net(this, app.routes::refreshOrCached, this::showRoutes);
        }
        loadSelected();
    }

    private void buildTabs() {
        if (role == Role.PASSENGER) {
            PortalPanel portal = new PortalPanel(app);
            addTab("Thẻ của tôi", portal, portal::load);
            return;
        }
        boolean admin = role == Role.ADMIN;
        if (admin) {
            adminCards = new AdminCardPanel(app);
            addTab("Quản trị thẻ", adminCards, adminCards::loadPassengers);
            PassengerPanel passengers = new PassengerPanel(app, cardId -> {
                tabs.setSelectedComponent(adminCards);
                adminCards.prepareReissue(cardId);
            });
            addTab("Hành khách và thẻ", passengers, passengers::load);
            BlacklistPanel blacklist = new BlacklistPanel(app);
            addTab("Danh sách đen", blacklist, blacklist::load);
            reports = new ReportPanel(app);
            addTab("Báo cáo", reports, reports::load);
            trips = new TripPanel(app);
            addTab("Chuyến đi", trips, trips::load);
            AuditPanel audit = new AuditPanel(app);
            addTab("Nhật ký hệ thống", audit, audit::load);
            TransactionPanel anomalies = new TransactionPanel(app);
            addTab("Cảnh báo gian lận", anomalies, anomalies::load);
            RoutePanel routes = new RoutePanel(app, () -> showRoutes(app.routes.cached()));
            addTab("Tuyến và giá", routes, routes::load);
            AccountPanel accounts = new AccountPanel(app);
            addTab("Tài khoản", accounts, accounts::load);
        }
        if (admin || role == Role.KIOSK) {
            kiosk = new KioskPanel(app);
            addTab("Máy bán vé", kiosk, () -> { });
        }
        if (admin || role == Role.TERMINAL) {
            terminal = new TerminalPanel(app);
            addTab("Máy quẹt trên xe", terminal, () -> { });
        }
        monitor = new MonitorPanel(app);
        addTab("Hàng đợi và APDU", monitor, monitor::refresh);
    }

    private void addTab(String title, Component panel, Runnable loader) {
        tabs.addTab(title, panel);
        loaders.put(panel, loader);
    }

    private void loadSelected() {
        loaders.get(tabs.getSelectedComponent()).run();
    }

    JTabbedPane tabs() {
        return tabs;
    }

    KioskPanel kiosk() {
        return kiosk;
    }

    TerminalPanel terminal() {
        return terminal;
    }

    private void showRoutes(List<Route> routes) {
        if (kiosk != null) {
            kiosk.showRoutes(routes);
        }
        if (terminal != null) {
            terminal.showRoutes(routes);
        }
        if (reports != null) {
            reports.showRoutes(routes);
            trips.showRoutes(routes);
        }
    }

    /** Trên EDT, sau mỗi lần đồng bộ nền. */
    public void showState(BackgroundSync.State s) {
        var session = app.backend.getSession();
        String who = offline ? "Ngoại tuyến"
                : role.label + (session == null ? "" : " (" + session.displayName() + ")");
        status.setText(who + " - Backend " + (s.online() ? "đang kết nối" : "mất kết nối")
                + (s.online() && !s.loggedIn() ? ", chưa đăng nhập" : ""));
        status.setForeground(s.online() && s.loggedIn() ? UiTheme.SUCCESS : UiTheme.DANGER);
        problem.setText(s.problem() == null ? " " : s.problem());
        showQueue();
    }

    private void showQueue() {
        if (!role.isStaff()) {
            queueStatus.setText(" "); // hàng đợi giao dịch là việc của máy bán vé và máy quẹt
            return;
        }
        try {
            int pending = app.queue.size();
            int rejected = app.queue.rejected().size();
            queueStatus.setText("Chờ đồng bộ: " + pending + " | Bị từ chối: " + rejected);
            queueStatus.setForeground(rejected > 0 ? UiTheme.DANGER : pending > 0 ? UiTheme.WARNING
                    : UiTheme.TEXT_MUTED);
        } catch (LocalStorageException e) {
            problem.setText(e.getMessage());
        }
    }
}
