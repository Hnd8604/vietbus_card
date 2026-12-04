package com.buscard.desktop.ui;

import java.awt.Component;
import javax.swing.JOptionPane;
import javax.swing.JPasswordField;
import javax.swing.SwingUtilities;
import javax.swing.event.AncestorEvent;
import javax.swing.event.AncestorListener;

/** Hộp thoại thông báo tiếng Việt. Mỗi hàm trả về null / false khi bị hủy. */
final class Dialogs {

    private Dialogs() {
    }

    static void error(Component owner, String message) {
        JOptionPane.showMessageDialog(owner, wrap(message), "Lỗi", JOptionPane.ERROR_MESSAGE);
    }

    static void warn(Component owner, String message) {
        JOptionPane.showMessageDialog(owner, wrap(message), "Cảnh báo", JOptionPane.WARNING_MESSAGE);
    }

    static void info(Component owner, String message) {
        JOptionPane.showMessageDialog(owner, wrap(message), "Thông báo", JOptionPane.INFORMATION_MESSAGE);
    }

    static boolean confirm(Component owner, String message) {
        Object[] options = {"Đồng ý", "Hủy"};
        return JOptionPane.showOptionDialog(owner, wrap(message), "Xác nhận", JOptionPane.DEFAULT_OPTION,
                JOptionPane.WARNING_MESSAGE, null, options, options[1]) == 0;
    }

    static String text(Component owner, String message, String initial) {
        return (String) JOptionPane.showInputDialog(owner, wrap(message), "Nhập dữ liệu",
                JOptionPane.QUESTION_MESSAGE, null, null, initial);
    }

    static String pin(Component owner, String message) {
        JPasswordField field = new JPasswordField(12);
        Object[] options = {"Xác nhận", "Hủy"};
        field.addAncestorListener(new AncestorListener() {
            @Override
            public void ancestorAdded(AncestorEvent e) {
                SwingUtilities.invokeLater(field::requestFocusInWindow);
            }

            @Override
            public void ancestorRemoved(AncestorEvent e) {
            }

            @Override
            public void ancestorMoved(AncestorEvent e) {
            }
        });
        int choice = JOptionPane.showOptionDialog(owner, new Object[] {wrap(message), field}, "Nhập mã PIN",
                JOptionPane.DEFAULT_OPTION, JOptionPane.QUESTION_MESSAGE, null, options, options[0]);
        return choice == 0 ? new String(field.getPassword()) : null;
    }

    private static String wrap(String message) {
        String safe = message == null ? "" : message.replace("&", "&amp;").replace("<", "&lt;").replace("\n", "<br>");
        return safe.length() > 70 ? "<html><body style='width:340px'>" + safe + "</body></html>"
                : "<html>" + safe + "</html>";
    }
}
