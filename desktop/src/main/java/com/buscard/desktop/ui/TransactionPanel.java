package com.buscard.desktop.ui;

import com.buscard.desktop.AppContext;
import com.buscard.desktop.net.Api.Page;
import com.buscard.desktop.net.Api.Tx;
import com.buscard.desktop.service.Inputs;
import com.buscard.desktop.service.Labels;
import com.buscard.desktop.service.Money;
import java.awt.BorderLayout;
import java.awt.Component;
import java.util.List;
import javax.swing.DefaultListCellRenderer;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JPanel;
import javax.swing.JTextField;

/** Giao dịch đã đối soát; mặc định chỉ hiển thị giao dịch bị gắn cờ đáng ngờ. */
public final class TransactionPanel extends JPanel {

    private final AppContext app;
    private final JTextField cardId = new JTextField(14);
    private final JComboBox<String> type = new JComboBox<>(
            new String[] {"", "TOP_UP", "TAP_IN", "TAP_OUT", "BUY_PASS"});
    private final DateRange range = new DateRange(30);
    private final JCheckBox anomaliesOnly = new JCheckBox("Chỉ giao dịch bất thường", true);
    private final DataTable<Tx> table = new DataTable<>(List.<DataTable.Column<Tx>>of(
            DataTable.text("Mã thẻ", 120, Tx::cardId), DataTable.number("Bộ đếm", 55, Tx::txCounter),
            DataTable.text("Loại", 90, t -> Labels.code(t.txType())),
            DataTable.number("Số tiền", 85, t -> Money.format(t.amount())),
            DataTable.number("Số dư sau", 90, t -> Money.format(t.balanceAfter())),
            DataTable.text("Tuyến / trạm", 100, t -> KioskPanel.place(t.routeId(), t.stationId())),
            DataTable.text("Thời gian", 130, t -> Labels.time(t.txTime())),
            DataTable.text("Cảnh báo", 190, t -> Labels.anomaly(t.anomaly())))).paged(this::load);

    public TransactionPanel(AppContext app) {
        this.app = app;
        UiTheme.screen(this);
        anomaliesOnly.setOpaque(false);
        type.setRenderer(new DefaultListCellRenderer() {
            @Override
            public Component getListCellRendererComponent(JList<?> list, Object value, int index, boolean selected,
                                                          boolean focus) {
                return super.getListCellRendererComponent(list, "".equals(value) ? "Mọi loại"
                        : Labels.code((String) value), index, selected, focus);
            }
        });
        JPanel body = new JPanel(new BorderLayout(0, 8));
        body.add(UiTheme.row(anomaliesOnly, new JLabel("Mã thẻ:"), cardId, type, range,
                UiTheme.primary("Xem", table::firstPage),
                UiTheme.danger("Đưa thẻ vào danh sách đen", this::onBlock)), BorderLayout.NORTH);
        body.add(table, BorderLayout.CENTER);
        add(UiTheme.createSectionCard("Cảnh báo gian lận và đối soát giao dịch", body), BorderLayout.CENTER);
    }

    public void load() {
        DateRange.Value v = range.valueOrWarn(this);
        if (v == null) {
            return;
        }
        String id = cardId.getText().trim();
        String t = (String) type.getSelectedItem();
        boolean only = anomaliesOnly.isSelected();
        int page = table.page();
        Async.net(this, () -> app.backend.transactions(id, t, v.from(), v.to(), only, page, DataTable.PAGE_SIZE),
                (Page<Tx> p) -> table.show(p.items(), p.total()));
    }

    private void onBlock() {
        Tx tx = table.selected();
        if (tx == null) {
            Dialogs.error(this, "Hãy chọn một giao dịch");
            return;
        }
        String reason = Dialogs.text(this, "Đưa thẻ " + tx.cardId() + " vào danh sách đen. Nhập lý do",
                Labels.anomaly(tx.anomaly()));
        if (reason != null) {
            Async.net(this, () -> {
                app.backend.addToBlacklist(tx.cardId(), Inputs.reason(reason));
                app.blacklist.refresh();
                return null;
            }, done -> Dialogs.info(this, "Đã đưa thẻ " + tx.cardId() + " vào danh sách đen"));
        }
    }
}
