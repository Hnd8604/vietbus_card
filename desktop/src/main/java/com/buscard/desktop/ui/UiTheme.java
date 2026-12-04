package com.buscard.desktop.ui;

import com.formdev.flatlaf.FlatClientProperties;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.GraphicsEnvironment;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.util.Arrays;
import java.util.List;
import java.awt.Color;
import java.awt.Font;
import java.awt.Insets;
import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.UIManager;

/** Bảng màu hiện đại dùng chung, thuộc tính FlatLaf và hàm hỗ trợ thẻ bo tròn cho VietBus Desktop. */
public final class UiTheme {

    public static final Color BG_CANVAS = new Color(0xF1F5F9);      // Slate-100
    public static final Color BG_CARD = Color.WHITE;
    public static final Color BORDER_SUBTLE = new Color(0xE2E8F0);  // Slate-200
    public static final Color TEXT_PRIMARY = new Color(0x0F172A);   // Slate-900
    public static final Color TEXT_MUTED = new Color(0x64748B);     // Slate-500

    public static final Color PRIMARY = new Color(0x0284C7);        // Sky-600
    public static final Color PRIMARY_DARK = new Color(0x0369A1);
    public static final Color SUCCESS = new Color(0x059669);        // Emerald-600
    public static final Color SUCCESS_BG = new Color(0xECFDF5);
    public static final Color WARNING = new Color(0xD97706);        // Amber-600
    public static final Color WARNING_BG = new Color(0xFFFBEB);
    public static final Color DANGER = new Color(0xDC2626);         // Red-600
    public static final Color DANGER_BG = new Color(0xFEF2F2);
    public static final Color CONSOLE_BG = new Color(0x0F172A);     // Nền máy quẹt tối
    public static final Color CONSOLE_FG = new Color(0x38BDF8);     // Chữ màu cyan

    /** Thứ tự màu phân loại đã kiểm định cho biểu đồ: xanh dương, hổ phách, tím. */
    public static final Color[] SERIES = {new Color(0x0284C7), new Color(0xD97706), new Color(0x7C3AED)};

    private static final String FAMILY = pickFamily("Segoe UI", "Noto Sans", "Arial");
    private static final String MONO_FAMILY = pickFamily("DejaVu Sans Mono", "Noto Sans Mono", "Consolas");

    private UiTheme() {
    }

    private static String pickFamily(String... wanted) {
        List<String> available = Arrays.asList(
                GraphicsEnvironment.getLocalGraphicsEnvironment().getAvailableFontFamilyNames());
        return Arrays.stream(wanted).filter(available::contains).findFirst().orElse(Font.DIALOG);
    }

    public static Font font(int style, int size) {
        return new Font(FAMILY, style, size);
    }

    public static Font mono(int style, int size) {
        return new Font(MONO_FAMILY, style, size);
    }

    public static JLabel muted(String text) {
        JLabel l = new JLabel(text);
        l.setForeground(TEXT_MUTED);
        return l;
    }

    public static JButton button(String text, Runnable action) {
        JButton b = new JButton(text);
        styleSoftButton(b);
        b.addActionListener(e -> action.run());
        return b;
    }

    public static JButton primary(String text, Runnable action) {
        JButton b = new JButton(text);
        stylePrimaryButton(b);
        b.addActionListener(e -> action.run());
        return b;
    }

    public static JButton danger(String text, Runnable action) {
        JButton b = new JButton(text);
        styleDangerButton(b);
        b.addActionListener(e -> action.run());
        return b;
    }

    /** Dòng trong suốt căn trái. */
    public static JPanel row(Component... parts) {
        JPanel p = new JPanel(new WrapLayout(FlowLayout.LEFT, 8, 4));
        p.setOpaque(false);
        for (Component c : parts) {
            p.add(c);
        }
        return p;
    }

    /** Lưới nhãn/ô nhập trong suốt, mỗi dòng một cặp. */
    public static JPanel form(Object... labelsAndFields) {
        JPanel p = new JPanel(new GridBagLayout());
        p.setOpaque(false);
        GridBagConstraints c = new GridBagConstraints();
        c.insets = new Insets(4, 4, 4, 4);
        c.fill = GridBagConstraints.HORIZONTAL;
        for (int i = 0; i < labelsAndFields.length; i += 2) {
            c.gridy = i / 2;
            c.gridx = 0;
            c.weightx = 0;
            p.add(new JLabel((String) labelsAndFields[i]), c);
            c.gridx = 1;
            c.weightx = 1;
            p.add((Component) labelsAndFields[i + 1], c);
        }
        return p;
    }

    /** Cột độ rộng cố định mà các thẻ bên trong giữ chiều cao tự nhiên. */
    public static JPanel side(JPanel column, int width) {
        JPanel p = new JPanel(new BorderLayout());
        p.setOpaque(false);
        p.add(column, BorderLayout.NORTH);
        p.setPreferredSize(new Dimension(width, 100));
        return p;
    }

    /** Panel gốc của một màn hình. */
    public static void screen(JPanel p) {
        p.setLayout(new BorderLayout(14, 14));
        p.setBackground(BG_CANVAS);
        p.setBorder(BorderFactory.createEmptyBorder(14, 16, 14, 16));
    }

    public static void installLookAndFeelDefaults() {
        UIManager.put("Panel.background", BG_CANVAS);
        UIManager.put("TabbedPane.background", BG_CANVAS);
        UIManager.put("TabbedPane.selectedBackground", BG_CARD);
        UIManager.put("TabbedPane.underlineColor", PRIMARY);
        UIManager.put("TabbedPane.tabHeight", 42);
        UIManager.put("TabbedPane.tabInsets", new Insets(8, 18, 8, 18));
        UIManager.put("Button.arc", 10);
        UIManager.put("Component.arc", 10);
        UIManager.put("TextComponent.arc", 8);
        UIManager.put("ScrollBar.thumbArc", 999);
        UIManager.put("ScrollBar.width", 10);
        UIManager.put("Table.showHorizontalLines", true);
        UIManager.put("Table.showVerticalLines", false);
        UIManager.put("Table.gridColor", BORDER_SUBTLE);
        UIManager.put("Table.rowHeight", 28);

        Font base = font(Font.PLAIN, 13);
        UIManager.put("defaultFont", base);
    }

    /** Tạo panel thẻ bo tròn màu trắng gọn gàng với nhãn tiêu đề in đậm. */
    public static JPanel createSectionCard(String title, JPanel body) {
        JPanel card = new JPanel(new BorderLayout(0, 10));
        card.setBackground(BG_CARD);
        card.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(BORDER_SUBTLE, 1, true),
                BorderFactory.createEmptyBorder(14, 16, 14, 16)
        ));
        card.putClientProperty(FlatClientProperties.STYLE, "arc: 14");

        if (title != null && !title.isEmpty()) {
            JLabel lbl = new JLabel(title);
            lbl.setFont(font(Font.BOLD, 14));
            lbl.setForeground(TEXT_PRIMARY);
            lbl.setBorder(BorderFactory.createCompoundBorder(
                    BorderFactory.createMatteBorder(0, 0, 1, 0, BORDER_SUBTLE),
                    BorderFactory.createEmptyBorder(0, 0, 8, 0)
            ));
            card.add(lbl, BorderLayout.NORTH);
        }

        body.setOpaque(false);
        card.add(body, BorderLayout.CENTER);
        return card;
    }

    public static void stylePrimaryButton(JButton btn) {
        btn.setFont(font(Font.BOLD, 13));
        btn.putClientProperty(FlatClientProperties.STYLE,
                "background: #0284C7; foreground: #FFFFFF; hoverBackground: #0369A1; "
                        + "pressedBackground: #075985; focusedBorderColor: #38BDF8; arc: 10; borderWidth: 0");
    }

    public static void styleSuccessButton(JButton btn) {
        btn.setFont(font(Font.BOLD, 13));
        btn.putClientProperty(FlatClientProperties.STYLE,
                "background: #059669; foreground: #FFFFFF; hoverBackground: #047857; "
                        + "pressedBackground: #065F46; arc: 10; borderWidth: 0");
    }

    public static void styleDangerButton(JButton btn) {
        btn.setFont(font(Font.BOLD, 12));
        btn.putClientProperty(FlatClientProperties.STYLE,
                "background: #FEE2E2; foreground: #B91C1C; hoverBackground: #FECACA; "
                        + "borderColor: #FCA5A5; arc: 10");
    }

    public static void styleSoftButton(JButton btn) {
        btn.setFont(font(Font.BOLD, 12));
        btn.putClientProperty(FlatClientProperties.STYLE,
                "background: #F1F5F9; foreground: #0F172A; hoverBackground: #E2E8F0; "
                        + "borderColor: #CBD5E1; arc: 10");
    }
}
