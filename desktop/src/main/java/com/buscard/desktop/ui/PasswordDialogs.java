package com.buscard.desktop.ui;

import java.awt.Component;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JPasswordField;
import javax.swing.SwingUtilities;
import javax.swing.event.AncestorEvent;
import javax.swing.event.AncestorListener;

/** Hộp thoại nhập mật khẩu tài khoản (không phải PIN thẻ). Trả về null khi bị hủy. */
final class PasswordDialogs {

    /** Ba ô của lần đổi mật khẩu. */
    record Change(String oldPassword, String newPassword, String again) {
    }

    /** Mật khẩu mới nhập hai lần. */
    record Fresh(String password, String again) {
    }

    private PasswordDialogs() {
    }

    static Change change(Component owner, String notice) {
        JPasswordField old = new JPasswordField(20);
        JPasswordField fresh = new JPasswordField(20);
        JPasswordField again = new JPasswordField(20);
        JPanel form = UiTheme.form("Mật khẩu hiện tại:", old, "Mật khẩu mới (ít nhất 8 ký tự):", fresh,
                "Nhập lại mật khẩu mới:", again);
        if (!ask(owner, "Đổi mật khẩu", notice, form, old)) {
            return null;
        }
        return new Change(new String(old.getPassword()), new String(fresh.getPassword()),
                new String(again.getPassword()));
    }

    static Fresh fresh(Component owner, String title, String notice) {
        JPasswordField fresh = new JPasswordField(20);
        JPasswordField again = new JPasswordField(20);
        JPanel form = UiTheme.form("Mật khẩu mới (ít nhất 8 ký tự):", fresh, "Nhập lại:", again);
        if (!ask(owner, title, notice, form, fresh)) {
            return null;
        }
        return new Fresh(new String(fresh.getPassword()), new String(again.getPassword()));
    }

    /** Mật khẩu tài khoản để xác nhận một thao tác. */
    static String confirm(Component owner, String notice) {
        JPasswordField field = new JPasswordField(20);
        JPanel form = UiTheme.form("Mật khẩu tài khoản:", field);
        return ask(owner, "Xác nhận bằng mật khẩu", notice, form, field) ? new String(field.getPassword()) : null;
    }

    private static boolean ask(Component owner, String title, String notice, JPanel form, JPasswordField first) {
        first.addAncestorListener(new AncestorListener() {
            @Override
            public void ancestorAdded(AncestorEvent e) {
                SwingUtilities.invokeLater(first::requestFocusInWindow);
            }

            @Override
            public void ancestorRemoved(AncestorEvent e) {
            }

            @Override
            public void ancestorMoved(AncestorEvent e) {
            }
        });
        Object[] options = {"Xác nhận", "Hủy"};
        Object[] message = notice == null ? new Object[] {form} : new Object[] {notice, form};
        return JOptionPane.showOptionDialog(owner, message, title, JOptionPane.DEFAULT_OPTION,
                JOptionPane.QUESTION_MESSAGE, null, options, options[0]) == 0;
    }
}
