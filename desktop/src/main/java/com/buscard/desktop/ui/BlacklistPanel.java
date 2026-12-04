package com.buscard.desktop.ui;

import com.buscard.desktop.AppContext;
import com.buscard.desktop.net.Api.BlacklistEntry;
import com.buscard.desktop.service.Errors;
import com.buscard.desktop.service.Inputs;
import com.buscard.desktop.service.Labels;
import java.awt.BorderLayout;
import java.util.List;
import java.util.concurrent.Callable;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JTextField;

/** Quản lý danh sách đen. */
public final class BlacklistPanel extends JPanel {

    private final AppContext app;
    private final JTextField cardId = new JTextField(14);
    private final JTextField reason = new JTextField(24);
    private final DataTable<BlacklistEntry> table = new DataTable<>(List.of(
            DataTable.text("Mã thẻ", 130, BlacklistEntry::cardId), DataTable.text("Nguồn", 90,
                    e -> Labels.code(e.source())), DataTable.text("Lý do", 260, BlacklistEntry::reason),
            DataTable.text("Người thêm", 100, BlacklistEntry::createdBy),
            DataTable.text("Thời gian", 140, e -> Labels.time(e.createdAt()))));

    public BlacklistPanel(AppContext app) {
        this.app = app;
        UiTheme.screen(this);
        JPanel body = new JPanel(new BorderLayout(0, 8));
        body.add(UiTheme.row(new JLabel("Mã thẻ:"), cardId, new JLabel("Lý do:"), reason,
                UiTheme.primary("Thêm vào danh sách đen", this::onAdd), UiTheme.danger("Gỡ thẻ đã chọn",
                        this::onRemove), UiTheme.button("Làm mới", this::load)), BorderLayout.NORTH);
        body.add(table, BorderLayout.CENTER);
        add(UiTheme.createSectionCard("Danh sách đen", body), BorderLayout.CENTER);
    }

    public void load() {
        change(() -> null);
    }

    /** Chạy một thay đổi, rồi tải lại cả bảng lẫn bản sao dùng khi quẹt thẻ. */
    private void change(Callable<?> work) {
        Async.net(this, () -> {
            work.call();
            app.blacklist.refresh();
            return app.blacklist.snapshot().entries();
        }, entries -> table.show(entries));
    }

    private void onAdd() {
        try {
            String id = Inputs.cardId(cardId.getText());
            String why = Inputs.reason(reason.getText());
            change(() -> app.backend.addToBlacklist(id, why));
        } catch (RuntimeException e) {
            Dialogs.error(this, Errors.describe(e));
        }
    }

    private void onRemove() {
        BlacklistEntry e = table.selected();
        if (e == null) {
            Dialogs.error(this, "Hãy chọn một dòng");
        } else if (Dialogs.confirm(this, "Gỡ thẻ " + e.cardId() + " khỏi danh sách đen?")) {
            change(() -> {
                app.backend.removeFromBlacklist(e.cardId());
                return null;
            });
        }
    }
}
