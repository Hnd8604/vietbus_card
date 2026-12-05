package com.buscard.desktop;

import com.buscard.desktop.card.CardSlotManager;
import com.buscard.desktop.net.Api.Login;
import com.buscard.desktop.net.Api.Role;
import com.buscard.desktop.ui.Async;
import com.buscard.desktop.ui.LoginPanel;
import com.buscard.desktop.ui.MainPanel;
import com.buscard.desktop.ui.PasswordFlow;
import com.buscard.desktop.ui.UiTheme;
import com.formdev.flatlaf.FlatLightLaf;
import java.awt.Dimension;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.util.Objects;
import javax.swing.JDialog;
import javax.swing.JFrame;
import javax.swing.SwingUtilities;

/** Cửa sổ ứng dụng: đăng nhập, rồi các màn hình của vai trò. */
public final class VietBusApp extends JFrame {

    private static final long SYNC_PERIOD_MS = 20_000;

    private final AppContext app;
    private MainPanel main;
    private Role role;
    private String user;
    private boolean offline;
    private JDialog loginDialog;

    public VietBusApp(AppContext app) {
        super("VietBus Card - Hệ thống thẻ xe buýt thông minh");
        this.app = app;
        setPreferredSize(new Dimension(1280, 820));
        setMinimumSize(new Dimension(1024, 680));
        setDefaultCloseOperation(DO_NOTHING_ON_CLOSE);
        addWindowListener(new WindowAdapter() {
            @Override
            public void windowClosing(WindowEvent e) {
                setVisible(false);
                // Để thao tác thẻ đang chạy hoàn tất, rồi rút thẻ để ảnh chip được lưu.
                Async.card(VietBusApp.this, () -> {
                    app.close();
                    return null;
                }, done -> System.exit(0), t -> System.exit(1));
            }
        });
        Async.setLoginPrompt(this::promptLogin);
        app.backend.setOnAuthRequired(() -> SwingUtilities.invokeLater(this::promptLogin));
        app.sync.setListener(s -> SwingUtilities.invokeLater(() -> {
            if (main != null) {
                main.showState(s);
            }
        }));
        app.sync.start(SYNC_PERIOD_MS);
        showLogin(" ");
        pack();
        setLocationRelativeTo(null);
    }

    private void showLogin(String notice) {
        main = null;
        setContentPane(new LoginPanel(app, notice, this::loggedIn, () -> open(Role.TERMINAL, true)));
        revalidate();
    }

    private void loggedIn(Login login) {
        if (login.mustChangePassword()) {
            PasswordFlow.run(this, app, "Tài khoản đang dùng mật khẩu do quản trị viên đặt.\n"
                    + "Hãy đổi mật khẩu trước khi tiếp tục.", changed -> {
                        if (changed) {
                            open(login.role(), false, login.username());
                        } else {
                            logout();
                        }
                    });
            return;
        }
        open(login.role(), false, login.username());
    }

    private void open(Role newRole, boolean offlineMode) {
        open(newRole, offlineMode, null);
    }

    private void open(Role newRole, boolean offlineMode, String newUser) {
        // Hành khách chỉ thấy dữ liệu của chính mình: người khác đăng nhập thì dựng lại màn hình.
        boolean samePerson = newRole.isStaff() || Objects.equals(newUser, user);
        if (main != null && newRole == role && offlineMode == offline && samePerson) {
            app.sync.runSoon();
            return; // cùng người vận hành tiếp tục sau khi phiên hết hạn
        }
        role = newRole;
        offline = offlineMode;
        user = newUser;
        // Màn hình của vai trò khác không được tiếp tục lắng nghe sự kiện thẻ.
        app.slots.clearListeners();
        app.slots.addListener(app.workspace);
        Async.card(this, () -> {
            app.slots.eject();
            return null;
        }, done -> {
            main = new MainPanel(app, role, offline, this::promptLogin, this::logout);
            setContentPane(main);
            revalidate();
            app.sync.runSoon();
        });
    }

    private void logout() {
        Async.net(this, () -> {
            app.backend.logout();
            return null;
        }, done -> showLogin(" "));
    }

    /** Phiên hết hạn: đăng nhập lại chồng lên màn hình hiện tại; giao dịch trong hàng đợi không bị đụng đến. */
    private void promptLogin() {
        if (main == null || loginDialog != null) {
            return;
        }
        loginDialog = new JDialog(this, "Đăng nhập", true);
        loginDialog.setContentPane(new LoginPanel(app, offline ? " " : "Phiên đăng nhập đã hết hạn", login -> {
            loginDialog.dispose();
            loggedIn(login);
        }, null));
        loginDialog.setSize(560, 400);
        loginDialog.setLocationRelativeTo(this);
        loginDialog.setVisible(true); // chặn cho đến khi đóng
        loginDialog = null;
    }

    public static void main(String[] args) {
        String url = System.getProperty("backend.url",
                System.getenv().getOrDefault("BACKEND_URL", "http://localhost:8080"));
        FlatLightLaf.setup();
        UiTheme.installLookAndFeelDefaults();
        SwingUtilities.invokeLater(() -> new VietBusApp(new AppContext(url, CardSlotManager.defaultCardsDir()))
                .setVisible(true));
    }
}
