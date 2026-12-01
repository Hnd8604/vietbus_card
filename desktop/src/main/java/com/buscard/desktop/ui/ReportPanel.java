package com.buscard.desktop.ui;

import com.buscard.desktop.AppContext;
import com.buscard.desktop.net.Api.Revenue;
import com.buscard.desktop.net.Api.Ridership;
import com.buscard.desktop.net.Api.Route;
import com.buscard.desktop.net.Api.Summary;
import com.buscard.desktop.service.Money;
import com.buscard.desktop.ui.StackedBarChart.Bar;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Font;
import java.awt.GridLayout;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JTabbedPane;

/** Ridership and revenue by route and day. */
public final class ReportPanel extends JPanel {

    private record Data(Summary summary, List<Ridership> rides, List<Revenue> revenue) {
    }

    private final AppContext app;
    private final DateRange range = new DateRange(7);
    private final RouteFilter route = new RouteFilter();
    private final JLabel[] tiles = new JLabel[6];
    private final StackedBarChart ridesChart = new StackedBarChart(new String[] {"Trả tiền lượt", "Vé tháng"},
            new Color[] {UiTheme.SERIES[0], UiTheme.SERIES[2]}, Money::number);
    private final StackedBarChart revenueChart = new StackedBarChart(
            new String[] {"Vé lượt", "Phạt quên quẹt", "Vé tháng"}, UiTheme.SERIES, ReportPanel::shortMoney);
    private final DataTable<Ridership> ridesTable = new DataTable<>(List.of(
            DataTable.text("Ngày", 100, Ridership::date), DataTable.text("Tuyến", 100, r -> r.routeCode()),
            DataTable.number("Lượt khách", 100, r -> Money.number(r.rides())),
            DataTable.number("Trong đó vé tháng", 120, r -> Money.number(r.passRides()))));
    private final DataTable<Revenue> revenueTable = new DataTable<>(List.of(
            DataTable.text("Ngày", 100, Revenue::date),
            DataTable.text("Tuyến", 100, r -> r.routeId() == 0 ? "Liên tuyến" : r.routeCode()),
            DataTable.number("Vé lượt", 100, r -> Money.format(r.fareRevenue())),
            DataTable.number("Phạt", 100, r -> Money.format(r.penaltyRevenue())),
            DataTable.number("Vé tháng", 100, r -> Money.format(r.passRevenue())),
            DataTable.number("Tổng", 100, r -> Money.format(r.total()))));

    public ReportPanel(AppContext app) {
        this.app = app;
        UiTheme.screen(this);
        JPanel north = new JPanel(new BorderLayout(0, 10));
        north.setOpaque(false);
        north.add(UiTheme.row(range, route, UiTheme.primary("Xem báo cáo", this::load)), BorderLayout.NORTH);
        JPanel kpis = new JPanel(new GridLayout(1, 0, 10, 0));
        kpis.setOpaque(false);
        String[] names = {"Lượt khách", "Doanh thu", "Tiền nạp vào ví", "Thẻ hoạt động",
            "Thẻ trong DS đen", "Giao dịch bất thường"};
        for (int i = 0; i < names.length; i++) {
            tiles[i] = new JLabel("-");
            tiles[i].setFont(UiTheme.font(Font.BOLD, 20));
            JPanel body = new JPanel(new BorderLayout());
            JLabel name = UiTheme.muted("<html>" + names[i] + "</html>");
            name.setFont(UiTheme.font(Font.PLAIN, 12));
            body.add(name, BorderLayout.NORTH);
            body.add(tiles[i], BorderLayout.SOUTH);
            kpis.add(UiTheme.createSectionCard(null, body));
        }
        north.add(kpis, BorderLayout.CENTER);
        add(north, BorderLayout.NORTH);

        JPanel charts = new JPanel(new GridLayout(1, 2, 12, 0));
        charts.setOpaque(false);
        charts.add(chart("Lượt khách theo ngày", ridesChart));
        charts.add(chart("Doanh thu theo ngày", revenueChart));
        JTabbedPane tables = new JTabbedPane();
        tables.addTab("Lượt khách theo tuyến, ngày", ridesTable);
        tables.addTab("Doanh thu theo tuyến, ngày", revenueTable);
        JPanel center = new JPanel(new GridLayout(2, 1, 0, 12));
        center.setOpaque(false);
        center.add(charts);
        center.add(tables);
        add(center, BorderLayout.CENTER);
    }

    private static JPanel chart(String title, StackedBarChart c) {
        JPanel body = new JPanel(new BorderLayout());
        body.add(c, BorderLayout.CENTER);
        return UiTheme.createSectionCard(title, body);
    }

    static String shortMoney(long v) {
        if (v >= 1_000_000) {
            return Money.number(v / 1_000_000) + (v % 1_000_000 >= 100_000 ? "," + v % 1_000_000 / 100_000 : "")
                    + " tr";
        }
        return v >= 1_000 ? Money.number(v / 1_000) + " k" : Money.number(v);
    }

    public void showRoutes(List<Route> routes) {
        route.showRoutes(routes);
    }

    public void load() {
        DateRange.Value v = range.valueOrWarn(this);
        if (v == null) {
            return;
        }
        Integer routeId = route.selectedId();
        Async.net(this, () -> new Data(app.backend.summary(v.from(), v.to()),
                app.backend.ridership(v.from(), v.to(), routeId), app.backend.revenue(v.from(), v.to(), routeId)),
                this::show);
    }

    private void show(Data d) {
        Summary s = d.summary();
        tiles[0].setText(Money.number(s.rides()));
        tiles[1].setText(Money.format(s.fareRevenue() + s.penaltyRevenue() + s.passRevenue()));
        tiles[2].setText(Money.format(s.topUpTotal()));
        tiles[3].setText(Money.number(s.activeCards()));
        tiles[4].setText(Money.number(s.blacklistedCards()));
        tiles[5].setText(Money.number(s.anomalies()));
        ridesTable.show(d.rides());
        revenueTable.show(d.revenue());

        Map<LocalDate, long[]> rides = new TreeMap<>();
        for (Ridership r : d.rides()) {
            long[] day = rides.computeIfAbsent(r.date(), k -> new long[2]);
            day[0] += r.rides() - r.passRides();
            day[1] += r.passRides();
        }
        ridesChart.show(bars(rides));
        Map<LocalDate, long[]> revenue = new TreeMap<>();
        for (Revenue r : d.revenue()) {
            long[] day = revenue.computeIfAbsent(r.date(), k -> new long[3]);
            day[0] += r.fareRevenue();
            day[1] += r.penaltyRevenue();
            day[2] += r.passRevenue();
        }
        revenueChart.show(bars(revenue));
    }

    private static List<Bar> bars(Map<LocalDate, long[]> days) {
        List<Bar> out = new ArrayList<>();
        days.forEach((date, values) -> out.add(new Bar(String.format("%02d-%02d", date.getDayOfMonth(),
                date.getMonthValue()), values)));
        return out;
    }
}
