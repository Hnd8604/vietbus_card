package com.buscard.desktop.ui;

import com.buscard.desktop.AppContext;
import com.buscard.desktop.net.Api.Login;
import com.buscard.desktop.service.Errors;
import java.awt.BorderLayout;
import java.awt.Font;
import java.awt.GridBagLayout;
import java.util.function.Consumer;
import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JPasswordField;
import javax.swing.JTextField;

/** Form đăng nhập, dùng làm màn hình đầu tiên và dùng lại khi phiên hết hạn. */
public final class LoginPanel extends JPanel {

    private final AppContext app;
    private final Consumer<Login> onLogin;
    private final JTextField url = new JTextField(22);
    private final JTextField user = new JTextField(22);
    private final JPasswordField password = new JPasswordField(22);
    private final JLabel message = new JLabel(" ");
    private final JButton login = UiTheme.primary("Đăng nhập", this::onSubmit);

    /** {@code onOffline} null thì ẩn tùy chọn ngoại tuyến. */
    public LoginPanel(AppContext app, String notice, Consumer<Login> onLogin, Runnable onOffline) {
        super(new GridBagLayout());
        this.app = app;
        this.onLogin = onLogin;
        setBackground(UiTheme.BG_CANVAS);
        url.setText(app.backend.getBaseUrl());
        message.setText(notice);
        message.setForeground(UiTheme.DANGER);

        JLabel title = new JLabel("VietBus Card");
        title.setFont(UiTheme.font(Font.BOLD, 26));
        title.setForeground(UiTheme.PRIMARY_DARK);
        JPanel head = new JPanel(new BorderLayout(0, 4));
        head.setOpaque(false);
        head.add(title, BorderLayout.NORTH);
        head.add(UiTheme.muted("Hệ thống thẻ xe buýt thông minh"), BorderLayout.SOUTH);

        JPanel buttons = new JPanel(new BorderLayout(0, 8));
        buttons.setOpaque(false);
        buttons.add(message, BorderLayout.NORTH);
        buttons.add(login, BorderLayout.CENTER);
        if (onOffline != null) {
            buttons.add(UiTheme.button("Chạy máy quẹt ngoại tuyến (không đăng nhập)", onOffline),
                    BorderLayout.SOUTH);
        }
        JPanel body = new JPanel(new BorderLayout(0, 16));
        body.add(head, BorderLayout.NORTH);
        body.add(UiTheme.form("Máy chủ:", url, "Tài khoản:", user, "Mật khẩu:", password), BorderLayout.CENTER);
        body.add(buttons, BorderLayout.SOUTH);
        add(UiTheme.createSectionCard(null, body));
        password.addActionListener(e -> onSubmit());
        user.addActionListener(e -> password.requestFocusInWindow());
    }

    /** Phạm vi package cho công cụ chụp màn hình. */
    void submit(String name, String secret) {
        user.setText(name);
        password.setText(secret);
        onSubmit();
    }

    private void onSubmit() {
        String name = user.getText().trim();
        String secret = new String(password.getPassword());
        try {
            app.backend.setBaseUrl(url.getText());
        } catch (IllegalArgumentException e) {
            message.setText(e.getMessage());
            return;
        }
        login.setEnabled(false);
        message.setText(" ");
        Async.net(this, () -> app.backend.login(name, secret), session -> {
            login.setEnabled(true);
            password.setText("");
            onLogin.accept(session);
        }, t -> {
            login.setEnabled(true);
            message.setText("<html><body style='width:260px'>" + Errors.describe(t) + "</body></html>");
        });
    }
}
