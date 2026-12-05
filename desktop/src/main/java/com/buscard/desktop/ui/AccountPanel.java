package com.buscard.desktop.ui;

import com.buscard.desktop.AppContext;
import com.buscard.desktop.net.Api.Page;
import com.buscard.desktop.net.Api.Role;
import com.buscard.desktop.net.Api.Route;
import com.buscard.desktop.net.Api.User;
import com.buscard.desktop.net.AuthRequiredException;
import com.buscard.desktop.service.Errors;
import com.buscard.desktop.service.Labels;
import java.awt.BorderLayout;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.Callable;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JPasswordField;
import javax.swing.JTextField;

/** Admin quản lý tài khoản nhân viên; tài khoản hành khách chỉ xem, khóa hoặc mở (mở tài khoản tại máy bán vé). */
public final class AccountPanel extends JPanel {

    private static final Role[] STAFF = {Role.ADMIN, Role.KIOSK, Role.TERMINAL};

    /** Mục "mọi tuyến" / "mọi vai trò" của các ô chọn. */
    private record Option<T>(T value, String label) {
        @Override
        public String toString() {
            return label;
        }
    }

    private final AppContext app;
    private final JTextField query = new JTextField(14);
    private final JComboBox<Option<Role>> roleFilter = new JComboBox<>();
    private final DataTable<User> table;

    public AccountPanel(AppContext app) {
        this.app = app;
        UiTheme.screen(this);
        table = new DataTable<>(List.<DataTable.Column<User>>of(
                DataTable.text("Tên đăng nhập", 120, User::username),
                DataTable.text("Họ tên", 160, u -> u.fullName() == null ? "" : u.fullName()),
                DataTable.text("Vai trò", 90, u -> u.role() == null ? "" : u.role().label),
                DataTable.text("Trạng thái", 150, AccountPanel::state),
                DataTable.text("Tuyến được gán", 140, this::routeLabel),
                DataTable.text("Hành khách", 80, u -> u.passengerId() == null ? "" : "#" + u.passengerId()),
                DataTable.text("Cập nhật", 130, u -> Labels.time(u.updatedAt())))).paged(this::load);
        roleFilter.addItem(new Option<>(null, "Mọi vai trò"));
        for (Role r : Role.values()) {
            roleFilter.addItem(new Option<>(r, r.label));
        }
        JPanel body = new JPanel(new BorderLayout(0, 8));
        body.add(UiTheme.row(new JLabel("Từ khóa:"), query, new JLabel("Vai trò:"), roleFilter,
                UiTheme.primary("Xem", table::firstPage), UiTheme.button("Thêm tài khoản", this::onCreate),
                UiTheme.button("Sửa", this::onEdit), UiTheme.button("Khóa / mở khóa", this::onToggle),
                UiTheme.danger("Đặt lại mật khẩu", this::onReset)), BorderLayout.NORTH);
        body.add(table, BorderLayout.CENTER);
        body.add(UiTheme.muted("Tài khoản mới và tài khoản vừa đặt lại mật khẩu phải đổi mật khẩu khi đăng nhập. "
                + "Tài khoản hành khách được mở và đặt lại mật khẩu tại máy bán vé bằng thẻ và PIN."),
                BorderLayout.SOUTH);
        add(UiTheme.createSectionCard("Tài khoản đăng nhập", body), BorderLayout.CENTER);
        query.addActionListener(e -> table.firstPage());
    }

    public void load() {
        String q = query.getText();
        @SuppressWarnings("unchecked")
        Option<Role> selected = (Option<Role>) roleFilter.getSelectedItem();
        Role role = selected == null ? null : selected.value();
        int page = table.page();
        Async.net(this, () -> app.accounts.users(q, role, page, DataTable.PAGE_SIZE),
                (Page<User> p) -> table.show(p.items(), p.total()));
    }

    private static String state(User u) {
        String s = u.enabled() ? "Hoạt động" : "Đã khóa";
        return u.mustChangePassword() ? s + ", phải đổi mật khẩu" : s;
    }

    private String routeLabel(User u) {
        if (u.role() != Role.TERMINAL) {
            return "";
        }
        if (u.routeId() == null) {
            return "Mọi tuyến";
        }
        // chỉ tra bản lưu đệm: hàm này chạy trên EDT khi vẽ bảng
        Route r = app.routes.cached().stream().filter(x -> x.routeId() == u.routeId()).findFirst().orElse(null);
        return r == null ? "Tuyến " + u.routeId() : r.code() + " - " + r.name();
    }

    // ------------------------------------------------------------------ thao tác

    /** Các ô của hộp thoại tạo / sửa; giữ nguyên giá trị khi phải hỏi lại sau lỗi. */
    private final class Form {
        final JTextField username = new JTextField(18);
        final JTextField fullName = new JTextField(18);
        final JComboBox<Role> role = new JComboBox<>(STAFF);
        final JComboBox<Option<Integer>> route = new JComboBox<>();
        final JCheckBox enabled = new JCheckBox("Cho phép đăng nhập", true);
        final JPasswordField password = new JPasswordField(18);
        final JPasswordField again = new JPasswordField(18);

        Form() {
            route.addItem(new Option<>(null, "Mọi tuyến"));
            for (Route r : app.routes.cached()) {
                route.addItem(new Option<>(r.routeId(), r.code() + " - " + r.name()));
            }
            role.addActionListener(e -> route.setEnabled(role.getSelectedItem() == Role.TERMINAL));
            route.setEnabled(false);
        }

        void select(Integer routeId) {
            for (int i = 0; i < route.getItemCount(); i++) {
                if (Objects.equals(route.getItemAt(i).value(), routeId)) {
                    route.setSelectedIndex(i);
                }
            }
        }

        Integer routeId() {
            @SuppressWarnings("unchecked")
            Option<Integer> o = (Option<Integer>) route.getSelectedItem();
            return o == null ? null : o.value();
        }

        boolean ask(String title, Object... labelsAndFields) {
            Object[] options = {"Lưu", "Hủy"};
            return JOptionPane.showOptionDialog(AccountPanel.this, UiTheme.form(labelsAndFields), title,
                    JOptionPane.DEFAULT_OPTION, JOptionPane.PLAIN_MESSAGE, null, options, options[0]) == 0;
        }
    }

    private void onCreate() {
        create(new Form());
    }

    private void create(Form f) {
        if (!f.ask("Thêm tài khoản nhân viên", "Tên đăng nhập:", f.username, "Họ tên:", f.fullName,
                "Vai trò:", f.role, "Tuyến (máy quẹt):", f.route, "Mật khẩu ban đầu:", f.password,
                "Nhập lại mật khẩu:", f.again)) {
            return;
        }
        String password = new String(f.password.getPassword());
        String again = new String(f.again.getPassword());
        retrying(() -> app.accounts.create(f.username.getText(), f.fullName.getText(),
                (Role) f.role.getSelectedItem(), password, again, f.routeId()), () -> create(f),
                "Đã tạo tài khoản. Người dùng phải đổi mật khẩu ở lần đăng nhập đầu.");
    }

    private void onEdit() {
        User u = selected();
        if (u == null) {
            return;
        }
        Form f = new Form();
        f.fullName.setText(u.fullName() == null ? "" : u.fullName());
        f.enabled.setSelected(u.enabled());
        if (u.role() == Role.PASSENGER) {
            f.role.addItem(Role.PASSENGER);
            f.role.setEnabled(false);
        }
        f.role.setSelectedItem(u.role());
        f.select(u.routeId());
        edit(u, f);
    }

    private void edit(User u, Form f) {
        if (!f.ask("Sửa tài khoản " + u.username(), "Họ tên:", f.fullName, "Vai trò:", f.role,
                "Tuyến (máy quẹt):", f.route, "Trạng thái:", f.enabled)) {
            return;
        }
        boolean revoke = f.role.getSelectedItem() != u.role() || !f.enabled.isSelected()
                || !Objects.equals(f.routeId(), u.routeId());
        retrying(() -> app.accounts.update(u, f.fullName.getText(), (Role) f.role.getSelectedItem(),
                f.enabled.isSelected(), f.routeId()), () -> edit(u, f),
                revoke ? "Đã lưu. Các phiên đăng nhập đang mở của tài khoản này đã bị đăng xuất." : "Đã lưu.");
    }

    private void onToggle() {
        User u = selected();
        if (u == null) {
            return;
        }
        boolean enable = !u.enabled();
        String what = (enable ? "Mở khóa" : "Khóa") + " tài khoản " + u.username() + "?"
                + (enable ? "" : "\nCác phiên đăng nhập đang mở sẽ bị đăng xuất.");
        if (Dialogs.confirm(this, what)) {
            change(() -> app.accounts.update(u, u.fullName() == null ? u.username() : u.fullName(), u.role(),
                    enable, u.routeId()), enable ? "Đã mở khóa." : "Đã khóa tài khoản.");
        }
    }

    private void onReset() {
        User u = selected();
        if (u == null) {
            return;
        }
        if (u.role() == Role.PASSENGER) {
            Dialogs.warn(this, "Mật khẩu hành khách được đặt lại tại máy bán vé bằng thẻ và PIN của chủ thẻ.");
            return;
        }
        PasswordDialogs.Fresh p = PasswordDialogs.fresh(this, "Đặt lại mật khẩu",
                "Mật khẩu tạm cho " + u.username() + ". Người dùng phải đổi khi đăng nhập.");
        if (p != null) {
            change(() -> app.accounts.resetPassword(u, p.password(), p.again()),
                    "Đã đặt lại mật khẩu. Các phiên đăng nhập đang mở đã bị đăng xuất.");
        }
    }

    private User selected() {
        User u = table.selected();
        if (u == null) {
            Dialogs.error(this, "Hãy chọn một tài khoản");
        }
        return u;
    }

    private void change(Callable<?> work, String done) {
        Async.net(this, work, ok -> {
            Dialogs.info(this, done);
            load();
        });
    }

    /** Lỗi nhập liệu hoặc Backend từ chối: báo lỗi rồi mở lại hộp thoại với giá trị đã nhập. */
    private void retrying(Callable<?> work, Runnable again, String done) {
        Async.net(this, work, ok -> {
            Dialogs.info(this, done);
            load();
        }, t -> {
            Dialogs.error(this, Errors.describe(t));
            if (!(t instanceof AuthRequiredException)) {
                again.run();
            }
        });
    }
}
