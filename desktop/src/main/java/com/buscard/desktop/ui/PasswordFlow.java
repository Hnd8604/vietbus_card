package com.buscard.desktop.ui;

import com.buscard.desktop.AppContext;
import com.buscard.desktop.net.AuthRequiredException;
import com.buscard.desktop.service.Errors;
import java.awt.Component;
import java.util.function.Consumer;

/** Luồng đổi mật khẩu của tài khoản đang đăng nhập, dùng ở thanh dưới và khi bị bắt buộc đổi. */
public final class PasswordFlow {

    private PasswordFlow() {
    }

    /** Hỏi cho đến khi đổi thành công hoặc người dùng hủy; {@code done} nhận true nếu đã đổi (trên EDT). */
    public static void run(Component owner, AppContext app, String notice, Consumer<Boolean> done) {
        PasswordDialogs.Change c = PasswordDialogs.change(owner, notice);
        if (c == null) {
            done.accept(false);
            return;
        }
        Async.net(owner, () -> {
            app.accounts.changePassword(c.oldPassword(), c.newPassword(), c.again());
            return null;
        }, ok -> {
            Dialogs.info(owner, "Đã đổi mật khẩu. Các phiên đăng nhập khác của tài khoản này đã bị đăng xuất.");
            done.accept(true);
        }, t -> {
            if (t instanceof AuthRequiredException) {
                done.accept(false); // phiên đã hết: form đăng nhập sẽ hiện ra
            } else {
                run(owner, app, Errors.describe(t), done);
            }
        });
    }
}
