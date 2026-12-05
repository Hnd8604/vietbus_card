package com.buscard.desktop.ui;

import com.buscard.common.CardConstants.PassType;
import com.buscard.desktop.AppContext;
import com.buscard.desktop.net.Api.Page;
import com.buscard.desktop.net.Api.PortalCard;
import com.buscard.desktop.net.Api.PortalMe;
import com.buscard.desktop.net.Api.PortalTx;
import com.buscard.desktop.net.Api.Trip;
import com.buscard.desktop.service.Labels;
import com.buscard.desktop.service.Money;
import com.buscard.desktop.service.PortalService;
import java.awt.BorderLayout;
import java.awt.Font;
import java.awt.GridLayout;
import java.util.List;
import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JTabbedPane;

/**
 * Cổng hành khách (đặc tả 11): thẻ, số dư đã đối soát, vé tháng, lịch sử giao dịch và chuyến đi của chính hành
 * khách, và tự báo mất thẻ. Nạp tiền, mua vé phải có thẻ và PIN tại máy bán vé.
 */
public final class PortalPanel extends JPanel {

    private final AppContext app;
    private final JLabel greeting = new JLabel(" ");
    private final JComboBox<PortalCard> cards = new JComboBox<>();
    private final JLabel status = new JLabel("-");
    private final JLabel balance = new JLabel("-");
    private final JLabel balanceNote = UiTheme.muted(" ");
    private final JLabel lowBalance = new JLabel("Số dư thấp, hãy nạp thêm tại máy bán vé");
    private final JLabel pass = new JLabel("-");
    private final JLabel expiry = new JLabel("-");
    private final JButton reportLost = UiTheme.danger("Báo mất thẻ này", this::onReportLost);
    private final DataTable<PortalTx> transactions = new DataTable<>(List.<DataTable.Column<PortalTx>>of(
            DataTable.text("Thời gian", 130, t -> Labels.time(t.txTime())),
            DataTable.text("Giao dịch", 100, t -> Labels.code(t.txType())),
            DataTable.number("Số tiền", 90, t -> Money.format(t.amount())),
            DataTable.number("Số dư sau", 90, t -> Money.format(t.balanceAfter())),
            DataTable.text("Tuyến / trạm", 170, PortalPanel::place))).paged(this::loadTransactions);
    private final DataTable<Trip> trips = new DataTable<>(TripPanel.columns(false)).paged(this::loadTrips);
    private boolean filling;

    public PortalPanel(AppContext app) {
        this.app = app;
        UiTheme.screen(this);
        greeting.setFont(UiTheme.font(Font.BOLD, 18));
        greeting.setForeground(UiTheme.PRIMARY_DARK);
        add(greeting, BorderLayout.NORTH);

        balance.setFont(UiTheme.font(Font.BOLD, 26));
        lowBalance.setOpaque(true);
        lowBalance.setBackground(UiTheme.WARNING_BG);
        lowBalance.setForeground(UiTheme.WARNING);
        lowBalance.setFont(UiTheme.font(Font.BOLD, 13));
        lowBalance.setBorder(BorderFactory.createEmptyBorder(6, 8, 6, 8));
        lowBalance.setVisible(false);
        status.setFont(UiTheme.font(Font.BOLD, 13));

        JPanel info = new JPanel(new GridLayout(0, 1, 0, 6));
        info.add(UiTheme.form("Thẻ:", cards, "Trạng thái:", status, "Hạn thẻ:", expiry, "Vé tháng:", pass));
        info.add(balance);
        info.add(balanceNote);
        info.add(lowBalance);
        info.add(UiTheme.row(reportLost, UiTheme.button("Làm mới", this::load)));
        JPanel column = new JPanel(new BorderLayout(0, 12));
        column.setOpaque(false);
        column.add(UiTheme.createSectionCard("Thẻ của tôi", info), BorderLayout.NORTH);
        column.add(UiTheme.createSectionCard("Lưu ý", noteBody()), BorderLayout.CENTER);
        add(UiTheme.side(column, 380), BorderLayout.WEST);

        JTabbedPane tabs = new JTabbedPane();
        tabs.addTab("Lịch sử giao dịch", padded(transactions));
        tabs.addTab("Chuyến đi", padded(trips));
        add(tabs, BorderLayout.CENTER);

        cards.addActionListener(e -> {
            if (!filling) {
                showCard();
                transactions.firstPage();
                trips.firstPage();
            }
        });
        showCard();
    }

    private static JPanel noteBody() {
        JPanel p = new JPanel(new GridLayout(0, 1, 0, 4));
        p.add(UiTheme.muted("<html>Nạp tiền, mua vé tháng, xem và sửa hồ sơ trên thẻ cần thẻ và mã PIN "
                + "tại máy bán vé.</html>"));
        p.add(UiTheme.muted("<html>Đã báo mất mà tìm lại được thẻ: mang thẻ ra quầy để hủy báo mất.</html>"));
        return p;
    }

    private static JPanel padded(JPanel content) {
        JPanel tab = new JPanel(new BorderLayout());
        tab.setBorder(BorderFactory.createEmptyBorder(12, 4, 4, 4));
        tab.add(content, BorderLayout.CENTER);
        return tab;
    }

    public void load() {
        String keep = selected() == null ? null : selected().cardId();
        Async.net(this, app.portal::overview, (PortalMe me) -> show(me, keep));
    }

    private void show(PortalMe me, String keepCardId) {
        greeting.setText("Xin chào, " + me.fullName() + (me.category() == null ? "" : " (" + me.category().label + ")"));
        filling = true;
        cards.removeAllItems();
        me.cards().forEach(cards::addItem);
        for (PortalCard c : me.cards()) {
            if (c.cardId().equals(keepCardId)) {
                cards.setSelectedItem(c);
            }
        }
        filling = false;
        showCard();
        transactions.firstPage();
        trips.firstPage();
    }

    private PortalCard selected() {
        return (PortalCard) cards.getSelectedItem();
    }

    private void showCard() {
        PortalCard c = selected();
        reportLost.setEnabled(c != null && c.canReportLost());
        lowBalance.setVisible(c != null && c.lowBalance() && "ACTIVE".equals(c.status()));
        if (c == null) {
            status.setText(cards.getItemCount() == 0 ? "Chưa có thẻ" : "-");
            balance.setText("-");
            balanceNote.setText(" ");
            pass.setText("-");
            expiry.setText("-");
            return;
        }
        String reason = c.statusReason() == null || c.statusReason().isBlank() ? "" : " - " + c.statusReason();
        status.setText("<html><body style='width:220px'>" + Labels.code(c.status()) + reason
                + (c.replacedBy() == null ? "" : " (thẻ mới: " + c.replacedBy() + ")") + "</body></html>");
        status.setForeground("ACTIVE".equals(c.status()) ? UiTheme.SUCCESS : UiTheme.DANGER);
        balance.setText(Money.format(c.balance()));
        balanceNote.setText("<html><body style='width:300px'>" + PortalService.balanceNote(c) + "</body></html>");
        expiry.setText(c.cardExpiry() == null ? "-" : c.cardExpiry().toString());
        String route = c.passRouteCode() != null ? c.passRouteCode() : String.valueOf(c.passRoute());
        pass.setText(c.passType() == null || c.passType() == PassType.NONE || c.passExpiry() == null ? "Không có"
                : (c.passType() == PassType.INTERLINE ? "Liên tuyến" : "Tuyến " + route) + ", đến " + c.passExpiry()
                        + (c.passActive() ? "" : " (đã hết hạn)"));
    }

    private void loadTransactions() {
        PortalCard c = selected();
        if (c == null) {
            transactions.show(List.of());
            return;
        }
        int page = transactions.page();
        Async.net(this, () -> app.portal.transactions(c.cardId(), page, DataTable.PAGE_SIZE),
                (Page<PortalTx> p) -> transactions.show(p.items(), p.total()));
    }

    private void loadTrips() {
        PortalCard c = selected();
        if (c == null) {
            trips.show(List.of());
            return;
        }
        int page = trips.page();
        Async.net(this, () -> app.portal.trips(c.cardId(), page, DataTable.PAGE_SIZE),
                (Page<Trip> p) -> trips.show(p.items(), p.total()));
    }

    private void onReportLost() {
        PortalCard c = selected();
        if (c == null || !Dialogs.confirm(this, "Báo mất thẻ " + c.cardId() + "?\nThẻ sẽ bị khóa ngay và không "
                + "quẹt được nữa. Muốn dùng lại phải mang thẻ ra quầy.")) {
            return;
        }
        String reason = Dialogs.text(this, "Lý do (không bắt buộc, ví dụ: rơi trên xe)", "");
        if (reason == null) {
            return;
        }
        String password = PasswordDialogs.confirm(this, "Nhập mật khẩu tài khoản để xác nhận báo mất thẻ "
                + c.cardId());
        if (password == null) {
            return;
        }
        Async.net(this, () -> app.portal.reportLost(c, password, reason), lost -> {
            Dialogs.info(this, "Đã báo mất thẻ " + lost.cardId() + ". Thẻ đã bị khóa và đưa vào danh sách đen.");
            load();
        });
    }

    private static String place(PortalTx t) {
        if (t.routeId() == 0) {
            return "";
        }
        String route = "Tuyến " + (t.routeCode() == null ? t.routeId() : t.routeCode());
        return t.stationName() == null ? route : route + " / " + t.stationName();
    }
}
