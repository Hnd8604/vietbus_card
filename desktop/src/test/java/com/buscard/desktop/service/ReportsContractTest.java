package com.buscard.desktop.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.buscard.common.CardConstants.Category;
import com.buscard.common.CardConstants.RouteMode;
import com.buscard.desktop.net.Api.Route;
import com.buscard.desktop.net.Api.Station;
import com.buscard.desktop.net.Api.Tx;
import com.buscard.desktop.net.BackendRejectedException;
import com.buscard.desktop.support.DesktopTest;
import com.buscard.desktop.support.SampleData;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Các lời gọi đứng sau màn hình báo cáo, chuyến đi, kiểm toán, bất thường, danh sách đen và tuyến. */
class ReportsContractTest extends DesktopTest {

    @Test
    void reportsTripsAndAuditAreParsed() {
        SampleData.fillReports(server, TODAY);
        assertEquals(14, app.backend.ridership(TODAY.minusDays(6), TODAY, null).size() / 3 * 2);
        assertTrue(app.backend.revenue(TODAY.minusDays(6), TODAY, null).get(0).total() > 0);
        assertTrue(app.backend.summary(TODAY.minusDays(6), TODAY).rides() > 0);
        assertEquals("OPEN", app.backend.trips(null, null, null, null, 0, 50).items().get(1).status());
        assertEquals("LOGIN", app.backend.auditLogs("", null, null, null, 0, 50).items().get(0).action());
    }

    @Test
    void anomaliesAreListed() {
        issued("BC01", Category.NORMAL, 50_000);
        server.anomalies.put("BC01#1", "COUNTER_GAP,FUTURE_TIME");
        Tx tx = app.backend.transactions(null, null, null, null, true, 0, 50).items().get(0);
        assertEquals("Thiếu giao dịch trước, Thời gian tương lai", Labels.anomaly(tx.anomaly()));
    }

    @Test
    void blacklistIsManagedByAdminOnly() {
        issued("BC01", Category.NORMAL, 50_000);
        app.backend.addToBlacklist("BC01", "gian lận");
        assertEquals(1, app.backend.blacklist().size());
        app.backend.removeFromBlacklist("BC01");
        assertEquals(0, app.backend.blacklist().size());
        login("kiosk");
        assertThrows(BackendRejectedException.class, () -> app.backend.addToBlacklist("BC01", "x"));
    }

    @Test
    void routesAreManagedAndCached() {
        Route r = new Route(50, "50", "Tuyến 50", RouteMode.DISTANCE, 6_000, 1_000, 12_000, 180_000,
                List.of(new Station(5001, 1, "A"), new Station(5002, 2, "B")));
        app.backend.createRoute(r);
        app.sync.runOnce();
        server.setDown(true);
        assertEquals(r, app.routes.find(50));
        server.setDown(false);
        app.backend.updateRoute(new Route(50, "50", "Tuyến 50 mới", RouteMode.FLAT, 6_000, 0, 6_000, 180_000,
                r.stations()));
        assertEquals("Tuyến 50 mới", app.routes.refresh().stream().filter(x -> x.routeId() == 50).findFirst()
                .orElseThrow().name());
        app.backend.deleteRoute(50);
        assertEquals(3, app.routes.refresh().size());
        issued("BC01", Category.NORMAL, 50_000);
        app.terminal.tapIn(app.slots.getClient(), route(1), station(1, 0), NOW);
        assertEquals(409, assertThrows(BackendRejectedException.class, () -> app.backend.deleteRoute(1)).status());
    }
}
