package com.buscard.desktop.support;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.buscard.common.BusCardClient;
import com.buscard.common.CardConstants.TxType;
import com.buscard.common.CardInfo;
import com.buscard.common.TxRecord;
import com.buscard.desktop.service.TerminalService.TapResult;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Helpers for the spec-derived tests: a fixed time of day (no dependence on the clock's minute), an extra DISTANCE
 * route whose maximum fare caps the distance price, and the money ledger check.
 */
public abstract class SpecSupport extends DesktopTest {

    /** 10:00 today: trips never cross midnight whatever time the build runs. */
    protected static final LocalDateTime AT = TODAY.atTime(10, 0);

    /** DISTANCE route 99: 4.000 + 3.000 per stop, capped at 15.000; 5 stations 9901..9905. */
    protected void addCappedRoute() {
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("routeId", 99);
        r.put("code", "99");
        r.put("name", "Tuyến 99 thử nghiệm");
        r.put("mode", "DISTANCE");
        r.put("baseFare", 4_000);
        r.put("farePerStation", 3_000);
        r.put("maxFare", 15_000);
        r.put("monthlyPassPrice", 200_000);
        List<Map<String, Object>> st = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            st.add(Map.of("stationId", 9901 + i, "sequenceOrder", i + 1, "name", "Trạm 99-" + (i + 1)));
        }
        r.put("stations", st);
        server.routes.add(r);
        app.routes.refresh();
    }

    protected TapResult in(BusCardClient c, int route, int station, LocalDateTime t) {
        return app.terminal.tapIn(c, route(route), station(route, station), t);
    }

    protected TapResult out(BusCardClient c, int route, int station, LocalDateTime t) {
        return app.terminal.tapOut(c, route(route), station(route, station), t);
    }

    /** Spec 7: a refusal changes nothing on the chip and still shows the balance. */
    protected static void assertRefused(TapResult r, CardInfo before, CardInfo after) {
        assertFalse(r.accepted(), r.message());
        assertNotNull(r.balance(), "balance must be shown on refusal: " + r.message());
        assertEquals(before.balance(), r.balance().longValue(), "shown balance: " + r.message());
        assertFalse(r.message() == null || r.message().isBlank(), "a message must be shown");
        assertEquals(0, r.charged());
        assertEquals(before.txCounter(), after.txCounter(), "refused tap must not write the chip: " + r.message());
        assertEquals(before.balance(), after.balance());
        assertEquals(before.onBoard(), after.onBoard());
    }

    /**
     * Money conservation for one card: the backend holds every counter 1..chip counter, and replaying them
     * (top-ups add, everything else subtracts) gives each signed balanceAfter and finally the chip balance.
     * Returns the sum of TOP_UP amounts.
     */
    protected long assertLedger(String cardId, CardInfo chip) {
        Map<Long, TxRecord> byCounter = new java.util.TreeMap<>();
        synchronized (server) {
            server.accepted.values().stream().filter(t -> t.cardId().equals(cardId))
                    .forEach(t -> byCounter.put(t.counter(), t));
        }
        long balance = 0;
        long topUps = 0;
        for (long i = 1; i <= chip.txCounter(); i++) {
            TxRecord t = byCounter.get(i);
            assertNotNull(t, cardId + ": backend is missing counter " + i + " of " + chip.txCounter()
                    + " (have " + byCounter.keySet() + ")");
            if (t.type() == TxType.TOP_UP) {
                balance += t.amount();
                topUps += t.amount();
            } else {
                balance -= t.amount();
            }
            assertEquals(balance, t.balanceAfter(), cardId + ": balance after counter " + i);
        }
        assertEquals(chip.txCounter(), byCounter.size(), cardId + ": backend has records the chip never made");
        assertEquals(chip.balance(), balance, cardId + ": chip balance vs ledger");
        assertEquals(chip.balance(), server.cards.get(cardId).balance, cardId + ": backend balance");
        assertTrue(server.anomalies.keySet().stream().noneMatch(k -> k.startsWith(cardId + "#")),
                cardId + ": anomalies " + server.anomalies);
        return topUps;
    }
}
