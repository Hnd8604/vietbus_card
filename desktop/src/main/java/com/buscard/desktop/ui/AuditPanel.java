package com.buscard.desktop.ui;

import com.buscard.desktop.AppContext;
import com.buscard.desktop.net.Api.AuditLog;
import com.buscard.desktop.net.Api.Page;
import com.buscard.desktop.service.Labels;
import java.awt.BorderLayout;
import java.util.List;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JTextField;

/** Nhật ký hoạt động hệ thống. */
public final class AuditPanel extends JPanel {

    private final AppContext app;
    private final JTextField query = new JTextField(14);
    private final JTextField action = new JTextField(12);
    private final DateRange range = new DateRange(30);
    private final DataTable<AuditLog> table = new DataTable<>(List.<DataTable.Column<AuditLog>>of(
            DataTable.text("Thời gian", 140, a -> Labels.time(a.time())),
            DataTable.text("Tài khoản", 90, AuditLog::username), DataTable.text("Vai trò", 80, AuditLog::role),
            DataTable.text("Hành động", 130, AuditLog::action), DataTable.text("Đối tượng", 130, AuditLog::target),
            DataTable.text("Chi tiết", 260, AuditLog::detail),
            DataTable.text("Kết quả", 80, a -> a.success() ? "Thành công" : "Thất bại"))).paged(this::load);

    public AuditPanel(AppContext app) {
        this.app = app;
        UiTheme.screen(this);
        JPanel body = new JPanel(new BorderLayout(0, 8));
        body.add(UiTheme.row(new JLabel("Từ khóa:"), query, new JLabel("Hành động:"), action, range,
                UiTheme.primary("Xem", table::firstPage)), BorderLayout.NORTH);
        body.add(table, BorderLayout.CENTER);
        add(UiTheme.createSectionCard("Nhật ký hoạt động hệ thống", body), BorderLayout.CENTER);
    }

    public void load() {
        DateRange.Value v = range.valueOrWarn(this);
        if (v == null) {
            return;
        }
        String q = query.getText().trim();
        String a = action.getText().trim();
        int page = table.page();
        Async.net(this, () -> app.backend.auditLogs(q, a, v.from(), v.to(), page, DataTable.PAGE_SIZE),
                (Page<AuditLog> p) -> table.show(p.items(), p.total()));
    }
}
