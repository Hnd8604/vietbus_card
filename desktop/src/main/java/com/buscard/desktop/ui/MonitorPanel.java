package com.buscard.desktop.ui;

import com.buscard.desktop.AppContext;
import com.buscard.desktop.net.LocalStorageException;
import com.buscard.desktop.net.OfflineTxQueue.PendingTx;
import com.buscard.desktop.net.OfflineTxQueue.RejectedTx;
import com.buscard.desktop.service.Labels;
import com.buscard.desktop.service.Money;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Font;
import java.awt.Toolkit;
import java.awt.datatransfer.StringSelection;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import javax.swing.BorderFactory;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JSplitPane;
import javax.swing.JTabbedPane;
import javax.swing.JTextArea;
import javax.swing.SwingUtilities;

/** Offline queue, rejected transactions and the (masked) APDU log. */
public final class MonitorPanel extends JPanel {

    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm:ss.SSS");
    private static final int MAX_LOG = 200_000;

    private final AppContext app;
    private final JTabbedPane lists = new JTabbedPane();
    private final DataTable<PendingTx> pending = new DataTable<>(List.<DataTable.Column<PendingTx>>of(
            DataTable.text("Mã thẻ", 120, PendingTx::cardId), DataTable.number("Bộ đếm", 60, PendingTx::txCounter),
            DataTable.text("Loại", 90, p -> Labels.code(p.txType())),
            DataTable.number("Số tiền", 90, p -> Money.format(p.amount())),
            DataTable.text("Tuyến / trạm", 110, p -> KioskPanel.place(p.routeId(), p.stationId())),
            DataTable.text("Lưu lúc", 130, p -> Labels.time(String.valueOf(p.queuedAt())))));
    private final DataTable<RejectedTx> rejected = new DataTable<>(List.<DataTable.Column<RejectedTx>>of(
            DataTable.text("Mã thẻ", 120, r -> r.tx().cardId()),
            DataTable.number("Bộ đếm", 60, r -> r.tx().txCounter()),
            DataTable.text("Loại", 90, r -> Labels.code(r.tx().txType())),
            DataTable.number("Số tiền", 90, r -> Money.format(r.tx().amount())),
            DataTable.text("Lý do Backend từ chối", 280, RejectedTx::reason),
            DataTable.text("Lúc", 130, r -> Labels.time(String.valueOf(r.rejectedAt())))));
    private final JTextArea log = new JTextArea();

    public MonitorPanel(AppContext app) {
        this.app = app;
        UiTheme.screen(this);
        JPanel pendingTab = new JPanel(new BorderLayout(0, 6));
        pendingTab.add(UiTheme.row(UiTheme.primary("Đồng bộ ngay", this::onSync),
                UiTheme.muted("Tự động đồng bộ định kỳ, theo đúng thứ tự bộ đếm của từng thẻ")), BorderLayout.NORTH);
        pendingTab.add(pending, BorderLayout.CENTER);
        JPanel rejectedTab = new JPanel(new BorderLayout(0, 6));
        rejectedTab.add(UiTheme.row(UiTheme.button("Gửi lại giao dịch đã chọn", this::onRetry),
                UiTheme.muted("Chip đã ghi nhận các giao dịch này; chúng được giữ lại để đối soát")),
                BorderLayout.NORTH);
        rejectedTab.add(rejected, BorderLayout.CENTER);
        lists.addTab("Chờ đồng bộ", pendingTab);
        lists.addTab("Bị từ chối", rejectedTab);

        log.setEditable(false);
        log.setBackground(UiTheme.CONSOLE_BG);
        log.setForeground(UiTheme.CONSOLE_FG);
        log.setCaretColor(Color.WHITE);
        log.setFont(UiTheme.mono(Font.PLAIN, 12));
        log.setBorder(BorderFactory.createEmptyBorder(8, 10, 8, 10));
        JPanel console = new JPanel(new BorderLayout(0, 6));
        console.add(UiTheme.row(UiTheme.button("Xóa", () -> log.setText("")),
                UiTheme.button("Sao chép", () -> Toolkit.getDefaultToolkit().getSystemClipboard()
                        .setContents(new StringSelection(log.getText()), null)),
                UiTheme.muted("PIN và dữ liệu cá nhân được che")), BorderLayout.NORTH);
        console.add(new JScrollPane(log), BorderLayout.CENTER);

        JPanel listBody = new JPanel(new BorderLayout());
        listBody.add(lists, BorderLayout.CENTER);
        JSplitPane split = new JSplitPane(JSplitPane.VERTICAL_SPLIT,
                UiTheme.createSectionCard("Hàng đợi giao dịch", listBody),
                UiTheme.createSectionCard("Nhật ký APDU", console));
        split.setResizeWeight(0.5);
        split.setBorder(null);
        split.setOpaque(false);
        add(split, BorderLayout.CENTER);
        app.queue.addListener(() -> SwingUtilities.invokeLater(this::refresh));
        refresh();
    }

    void refresh() {
        try {
            List<PendingTx> p = app.queue.pending();
            List<RejectedTx> r = app.queue.rejected();
            pending.show(p);
            rejected.show(r);
            lists.setTitleAt(0, "Chờ đồng bộ (" + p.size() + ")");
            lists.setTitleAt(1, "Bị từ chối (" + r.size() + ")");
            lists.setForegroundAt(1, r.isEmpty() ? null : UiTheme.DANGER);
        } catch (LocalStorageException e) {
            pending.message(e.getMessage());
            rejected.message(e.getMessage());
        }
    }

    /** Any thread. Entries arrive already masked from the slot manager. */
    public void appendLog(String entry) {
        SwingUtilities.invokeLater(() -> {
            if (log.getDocument().getLength() > MAX_LOG) {
                log.setText("");
            }
            log.append("[" + LocalTime.now().format(TIME) + "] " + entry + "\n");
            log.setCaretPosition(log.getDocument().getLength());
        });
    }

    private void onSync() {
        Async.net(this, app.transactions::syncAll, r -> Dialogs.info(this, "Đã nhận " + r.accepted()
                + ", bị từ chối " + r.rejected() + ", còn chờ " + r.remaining()));
    }

    private void onRetry() {
        RejectedTx r = rejected.selected();
        if (r == null) {
            Dialogs.error(this, "Hãy chọn một giao dịch");
            return;
        }
        Async.net(this, () -> {
            app.queue.retry(r);
            return app.transactions.syncAll();
        }, done -> refresh());
    }
}
