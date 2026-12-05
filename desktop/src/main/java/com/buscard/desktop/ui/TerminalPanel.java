package com.buscard.desktop.ui;

import com.buscard.common.BusCardClient;
import com.buscard.common.CardConstants.CardState;
import com.buscard.common.CardConstants.RouteMode;
import com.buscard.desktop.AppContext;
import com.buscard.desktop.net.Api.Login;
import com.buscard.desktop.net.Api.Role;
import com.buscard.desktop.net.Api.Route;
import com.buscard.desktop.net.Api.Station;
import com.buscard.desktop.service.Errors;
import com.buscard.desktop.service.KioskService;
import com.buscard.desktop.service.Labels;
import com.buscard.desktop.service.Money;
import com.buscard.desktop.service.TerminalService;
import com.buscard.desktop.service.TerminalService.TapResult;
import com.buscard.desktop.service.TransactionService.Status;
import com.formdev.flatlaf.FlatClientProperties;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.GridLayout;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.function.Function;
import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.SwingConstants;

/** Màn hình máy quẹt trên xe. */
public final class TerminalPanel extends CardPanel {

    private final JComboBox<Route> routeBox = new JComboBox<>();
    private final JComboBox<Station> stationBox = new JComboBox<>();
    private final JLabel mode = UiTheme.muted("Chưa có danh mục tuyến");
    private final JButton tapIn = big("QUẸT LÊN XE", "#059669", "#047857");
    private final JButton tapOut = big("QUẸT XUỐNG XE", "#0284C7", "#0369A1");

    private final JPanel screen = new JPanel();
    private final JLabel title = line(Font.BOLD, 26);
    private final JLabel detail = line(Font.PLAIN, 17);
    private final JLabel balance = line(Font.BOLD, 34);
    private final JLabel warning = line(Font.BOLD, 16);
    private final JLabel notes = line(Font.PLAIN, 14);
    private final JButton payWallet = UiTheme.primary("Trả bằng số dư", this::onPayWallet);
    /** Lần từ chối mà hành khách có thể bỏ qua; null khi không có gì để chọn. */
    private Choice choice;
    private boolean busy;

    /** Một lần quẹt bị từ chối, được giữ cố định: lựa chọn chỉ hợp lệ cho thẻ này tại nơi này. */
    private record Choice(String cardId, Route route, Station station) {
    }

    public TerminalPanel(AppContext app) {
        super(app);
        UiTheme.screen(this);
        add(UiTheme.createSectionCard("Cấu hình máy quẹt", UiTheme.form("Tuyến xe buýt:", routeBox, "Trạm hiện tại:",
                stationBox, "Giá vé:", mode)), BorderLayout.NORTH);
        routeBox.addActionListener(e -> onRoute());
        stationBox.addActionListener(e -> choose(null));

        JPanel buttons = new JPanel(new GridLayout(1, 2, 16, 0));
        buttons.setOpaque(false);
        buttons.setPreferredSize(new Dimension(400, 84));
        tapIn.addActionListener(e -> tap(true));
        tapOut.addActionListener(e -> tap(false));
        buttons.add(tapIn);
        buttons.add(tapOut);

        screen.setLayout(new BoxLayout(screen, BoxLayout.Y_AXIS));
        screen.setBorder(BorderFactory.createCompoundBorder(BorderFactory.createLineBorder(UiTheme.BORDER_SUBTLE),
                BorderFactory.createEmptyBorder(20, 24, 20, 24)));
        screen.add(Box.createVerticalGlue());
        for (JLabel l : new JLabel[] {title, detail, balance, warning, notes}) {
            screen.add(l);
            screen.add(Box.createVerticalStrut(10));
        }
        payWallet.setFont(UiTheme.font(Font.BOLD, 18));
        payWallet.setAlignmentX(CENTER_ALIGNMENT);
        payWallet.setVisible(false);
        screen.add(payWallet);
        screen.add(Box.createVerticalGlue());

        JPanel center = new JPanel(new BorderLayout(0, 14));
        center.setOpaque(false);
        center.add(buttons, BorderLayout.NORTH);
        center.add(screen, BorderLayout.CENTER);
        add(center, BorderLayout.CENTER);
        warning.setForeground(UiTheme.WARNING);
        cardChanged(true);
    }

    private static JLabel line(int style, int size) {
        JLabel l = new JLabel(" ", SwingConstants.CENTER);
        l.setFont(UiTheme.font(style, size));
        l.setAlignmentX(CENTER_ALIGNMENT);
        return l;
    }

    private static JButton big(String text, String color, String hover) {
        JButton b = new JButton(text);
        b.setFont(UiTheme.font(Font.BOLD, 20));
        b.putClientProperty(FlatClientProperties.STYLE, "background: " + color + "; foreground: #FFFFFF; "
                + "hoverBackground: " + hover + "; disabledBackground: #CBD5E1; disabledText: #64748B; arc: 16; "
                + "borderWidth: 0");
        return b;
    }

    public void showRoutes(List<Route> all) {
        // máy quẹt được gán tuyến chỉ chạy tuyến đó (Admin và chế độ ngoại tuyến không bị giới hạn)
        Login session = app.backend.getSession();
        Integer assigned = session != null && session.role() == Role.TERMINAL ? session.routeId() : null;
        List<Route> routes = TerminalService.routesFor(all, assigned);
        routeBox.setEnabled(assigned == null);
        routeBox.setToolTipText(assigned == null ? null : "Tài khoản máy quẹt này được gán cho một tuyến");
        Route selected = (Route) routeBox.getSelectedItem();
        Station at = (Station) stationBox.getSelectedItem();
        routeBox.removeAllItems();
        routes.forEach(routeBox::addItem);
        if (selected != null) {
            routes.stream().filter(r -> r.routeId() == selected.routeId()).findFirst()
                    .ifPresent(routeBox::setSelectedItem);
        }
        if (at != null) {
            for (int i = 0; i < stationBox.getItemCount(); i++) {
                if (stationBox.getItemAt(i).stationId() == at.stationId()) {
                    stationBox.setSelectedIndex(i);
                }
            }
        }
    }

    private void onRoute() {
        Route r = (Route) routeBox.getSelectedItem();
        stationBox.removeAllItems();
        if (r == null) {
            mode.setText("Chưa có danh mục tuyến");
            return;
        }
        mode.setText(r.mode() == RouteMode.FLAT
                ? "Đồng giá " + Money.format(r.baseFare()) + ", chỉ quẹt khi lên xe"
                : "Theo chặng: " + Money.format(r.baseFare()) + " + " + Money.format(r.farePerStation())
                        + "/trạm, tối đa " + Money.format(r.maxFare()));
        if (r.stations() != null) {
            r.stations().forEach(stationBox::addItem);
        }
        updateButtons();
    }

    /** Chọn thứ mà lần quẹt kế tiếp dùng; phạm vi package cho công cụ chụp màn hình. */
    void choose(int routeIndex, int stationIndex) {
        routeBox.setSelectedIndex(routeIndex);
        stationBox.setSelectedIndex(stationIndex);
    }

    void tap(boolean in) {
        Route r = (Route) routeBox.getSelectedItem();
        Station s = (Station) stationBox.getSelectedItem();
        if (busy || r == null || s == null) {
            return;
        }
        run(r, s, c -> in ? app.terminal.tapIn(c, r, s, LocalDateTime.now())
                : app.terminal.tapOut(c, r, s, LocalDateTime.now()));
    }

    void onPayWallet() {
        Choice chosen = choice;
        if (busy || chosen == null) {
            return;
        }
        run(chosen.route(), chosen.station(), c -> app.terminal.tapInWithWallet(c, chosen.cardId(), chosen.route(),
                chosen.station(), LocalDateTime.now()));
    }

    private void run(Route r, Station s, Function<BusCardClient, TapResult> work) {
        busy = true;
        choose(null);
        updateButtons();
        Async.card(this, () -> callCard(work), result -> {
            busy = false;
            updateButtons();
            showResult(result);
            if (card != null && card.cardId().equals(result.walletCardId())) {
                choose(new Choice(result.walletCardId(), r, s));
            }
        }, t -> {
            busy = false;
            updateButtons();
            paint(UiTheme.DANGER_BG, UiTheme.DANGER, "TỪ CHỐI", Errors.describe(t), " ", " ", List.of());
        });
    }

    private void choose(Choice offered) {
        choice = offered;
        payWallet.setVisible(offered != null);
    }

    private void showResult(TapResult r) {
        String balanceText = r.balance() == null ? " " : "Số dư: " + Money.format(r.balance());
        String warn = r.lowBalance() ? "Số dư thấp (dưới " + Money.format(TerminalService.LOW_BALANCE)
                + "), vui lòng nạp thêm" : " ";
        if (!r.accepted()) {
            paint(UiTheme.DANGER_BG, UiTheme.DANGER, r.alert() ? "THẺ BỊ CHẶN" : "TỪ CHỐI", r.message(), balanceText,
                    warn, r.notes());
            return;
        }
        boolean delivered = r.outcome().status() == Status.ACCEPTED;
        Color ink = delivered ? UiTheme.SUCCESS : UiTheme.WARNING;
        String what = r.tapIn() ? "LÊN XE THÀNH CÔNG" : "XUỐNG XE THÀNH CÔNG";
        String charged = r.passUsed() && r.charged() == 0 ? "Đã dùng vé tháng, không trừ tiền"
                : "Trừ tiền: " + Money.format(r.charged()) + (r.passUsed() ? " (lượt này dùng vé tháng)" : "");
        paint(delivered ? UiTheme.SUCCESS_BG : UiTheme.WARNING_BG, ink,
                what + (r.outcome().status() == Status.QUEUED ? " (NGOẠI TUYẾN)" : ""),
                charged + " - " + r.message(), balanceText, warn, r.notes());
    }

    private void paint(Color background, Color ink, String head, String text, String balanceText, String warn,
                       List<String> extra) {
        screen.setBackground(background);
        title.setForeground(ink);
        title.setText(head);
        detail.setText(center(text));
        balance.setText(balanceText);
        warning.setText(warn);
        notes.setText(extra.isEmpty() ? " " : center(String.join("\n", extra)));
    }

    private static String center(String text) {
        return "<html><div style='text-align:center'>" + text.replace("&", "&amp;").replace("<", "&lt;")
                .replace("\n", "<br>") + "</div></html>";
    }

    private void updateButtons() {
        boolean ready = !busy && card != null && stationBox.getItemCount() > 0;
        Route r = (Route) routeBox.getSelectedItem();
        tapIn.setEnabled(ready);
        tapOut.setEnabled(ready && r != null && r.mode() == RouteMode.DISTANCE);
    }

    @Override
    protected void cardChanged(boolean newCard) {
        updateButtons();
        if (newCard) {
            choose(null);
        }
        if (!newCard) {
            return; // giữ kết quả của lần quẹt gần nhất trên màn hình
        }
        if (card == null) {
            paint(Color.WHITE, UiTheme.TEXT_MUTED, "MỜI QUẸT THẺ", "Cắm thẻ vào khe để mô phỏng đưa thẻ lại gần",
                    " ", " ", List.of());
        } else {
            boolean issued = card.state() != CardState.INSTALLED;
            paint(Color.WHITE, UiTheme.PRIMARY, issued ? card.cardId() : "THẺ TRẮNG",
                    Labels.state(card, LocalDate.now()) + (card.onBoard() ? ", đang đi tuyến " + card.tripRoute() : ""),
                    issued ? "Số dư: " + Money.format(card.balance()) : " ",
                    KioskService.isLow(card) ? "Số dư thấp, vui lòng nạp thêm" : " ", List.of());
        }
    }
}
