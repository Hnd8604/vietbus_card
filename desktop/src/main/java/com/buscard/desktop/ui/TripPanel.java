package com.buscard.desktop.ui;

import com.buscard.desktop.AppContext;
import com.buscard.desktop.net.Api.Page;
import com.buscard.desktop.net.Api.Route;
import com.buscard.desktop.net.Api.Trip;
import com.buscard.desktop.service.Labels;
import com.buscard.desktop.service.Money;
import java.awt.BorderLayout;
import java.util.ArrayList;
import java.util.List;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JTextField;

/** Chuyến đi của toàn hệ thống. */
public final class TripPanel extends JPanel {

    private final AppContext app;
    private final JTextField cardId = new JTextField(12);
    private final RouteFilter route = new RouteFilter();
    private final DateRange range = new DateRange(30);
    private final DataTable<Trip> table;

    static List<DataTable.Column<Trip>> columns(boolean withCard) {
        List<DataTable.Column<Trip>> c = new ArrayList<>();
        if (withCard) {
            c.add(DataTable.text("Mã thẻ", 120, Trip::cardId));
        }
        c.add(DataTable.text("Tuyến", 55, Trip::routeCode));
        c.add(DataTable.text("Lên xe", 125, t -> Labels.minute(t.boardTime())));
        c.add(DataTable.text("Trạm lên", 110, Trip::boardStationName));
        c.add(DataTable.text("Xuống xe", 125, t -> Labels.minute(t.alightTime())));
        c.add(DataTable.text("Trạm xuống", 110, Trip::alightStationName));
        if (withCard) {
            c.add(DataTable.number("Số trạm", 60, Trip::stops));
        }
        c.add(DataTable.number("Tiền vé", 70, t -> t.passUsed() ? "Vé tháng"
                : t.fare() == null ? "" : Money.format(t.fare())));
        c.add(DataTable.number("Phạt", 70, t -> t.penalty() == null || t.penalty() == 0 ? ""
                : Money.format(t.penalty())));
        c.add(DataTable.text("Trạng thái", 115, t -> Labels.code(t.status())));
        return c;
    }

    public TripPanel(AppContext app) {
        this.app = app;
        UiTheme.screen(this);
        table = new DataTable<>(columns(true)).paged(this::load);
        JPanel body = new JPanel(new BorderLayout(0, 8));
        body.add(UiTheme.row(new JLabel("Mã thẻ:"), cardId, route, range,
                UiTheme.primary("Xem", () -> table.firstPage())), BorderLayout.NORTH);
        body.add(table, BorderLayout.CENTER);
        add(UiTheme.createSectionCard("Lịch sử chuyến đi", body), BorderLayout.CENTER);
    }

    public void showRoutes(List<Route> routes) {
        route.showRoutes(routes);
    }

    public void load() {
        DateRange.Value v = range.valueOrWarn(this);
        if (v == null) {
            return;
        }
        String id = cardId.getText().trim();
        Integer routeId = route.selectedId();
        int page = table.page();
        Async.net(this, () -> app.backend.trips(id, routeId, v.from(), v.to(), page, DataTable.PAGE_SIZE),
                (Page<Trip> p) -> table.show(p.items(), p.total()));
    }
}
