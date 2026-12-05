package com.buscard.desktop.service;

import com.buscard.desktop.net.Api.Login;
import com.buscard.desktop.net.Api.Page;
import com.buscard.desktop.net.Api.Role;
import com.buscard.desktop.net.Api.User;
import com.buscard.desktop.net.BackendClient;
import java.util.Locale;

/**
 * Tài khoản đăng nhập: đổi mật khẩu của chính mình (mọi vai trò) và quản lý tài khoản nhân viên (Admin). Kiểm tra
 * trước ở máy để báo lỗi sớm; Backend vẫn là nơi quyết định cuối cùng.
 */
public class AccountService {

    public static final int MIN_PASSWORD = 8;
    public static final int MAX_PASSWORD = 200;

    private final BackendClient backend;

    public AccountService(BackendClient backend) {
        this.backend = backend;
    }

    // ------------------------------------------------------------------ kiểm tra dữ liệu nhập

    /** @return tên đăng nhập đã đưa về chữ thường */
    public static String username(String raw) {
        String name = raw == null ? "" : raw.trim().toLowerCase(Locale.ROOT);
        if (!name.matches("[a-z0-9._-]{3,32}")) {
            throw new ServiceException(
                    "Tên đăng nhập gồm 3-32 ký tự: chữ thường không dấu, số, dấu chấm, gạch dưới, gạch ngang");
        }
        return name;
    }

    /** Mật khẩu mới, nhập hai lần. */
    public static String newPassword(String password, String again, String username) {
        if (password == null || password.length() < MIN_PASSWORD || password.length() > MAX_PASSWORD) {
            throw new ServiceException("Mật khẩu phải dài từ " + MIN_PASSWORD + " đến " + MAX_PASSWORD + " ký tự");
        }
        if (username != null && password.trim().equalsIgnoreCase(username.trim())) {
            throw new ServiceException("Mật khẩu không được trùng tên đăng nhập");
        }
        if (!password.equals(again)) {
            throw new ServiceException("Hai lần nhập mật khẩu không giống nhau");
        }
        return password;
    }

    public static String fullName(String raw) {
        String name = raw == null ? "" : raw.trim();
        if (name.isEmpty() || name.length() > 100) {
            throw new ServiceException("Họ tên không được để trống và không quá 100 ký tự");
        }
        return name;
    }

    // ------------------------------------------------------------------ của chính mình

    public Login session() {
        return backend.getSession();
    }

    public void changePassword(String oldPassword, String newPassword, String again) {
        Login me = backend.getSession();
        if (me == null) {
            throw new ServiceException("Chưa đăng nhập");
        }
        if (oldPassword == null || oldPassword.isEmpty()) {
            throw new ServiceException("Vui lòng nhập mật khẩu hiện tại");
        }
        String pw = newPassword(newPassword, again, me.username());
        if (pw.equals(oldPassword)) {
            throw new ServiceException("Mật khẩu mới phải khác mật khẩu hiện tại");
        }
        backend.changePassword(oldPassword, pw);
    }

    // ------------------------------------------------------------------ quản lý (Admin)

    public Page<User> users(String q, Role role, int page, int size) {
        return backend.users(q == null || q.isBlank() ? null : q.trim(), role, null, page, size);
    }

    /** Tuyến chỉ dành cho máy quẹt; vai trò khác luôn gửi null. */
    public User create(String username, String fullName, Role role, String password, String again, Integer routeId) {
        String name = username(username);
        requireStaff(role);
        return backend.createUser(name, fullName(fullName), role, newPassword(password, again, name),
                role == Role.TERMINAL ? routeId : null);
    }

    public User update(User user, String fullName, Role role, boolean enabled, Integer routeId) {
        if (user.role() == Role.PASSENGER) {
            role = Role.PASSENGER; // tài khoản hành khách không đổi được vai trò
        } else {
            requireStaff(role);
        }
        return backend.updateUser(user.username(), fullName(fullName), role, enabled,
                role == Role.TERMINAL ? routeId : null);
    }

    public User resetPassword(User user, String password, String again) {
        if (user.role() == Role.PASSENGER) {
            throw new ServiceException("Mật khẩu hành khách được đặt lại tại máy bán vé bằng thẻ và PIN của chủ thẻ");
        }
        return backend.resetUserPassword(user.username(), newPassword(password, again, user.username()));
    }

    private static void requireStaff(Role role) {
        if (role == null || !role.isStaff()) {
            throw new ServiceException("Chọn vai trò nhân viên: Quản trị, Máy bán vé hoặc Máy quẹt. "
                    + "Tài khoản hành khách được mở tại máy bán vé bằng thẻ và PIN.");
        }
    }
}
