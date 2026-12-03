package com.buscard.backend;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.buscard.backend.spec.MutableClock;
import com.buscard.backend.spec.SpecClockConfig;
import com.buscard.common.CardConstants;
import com.buscard.common.CardConstants.TxType;
import com.fasterxml.jackson.databind.JsonNode;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpMethod;

/**
 * Reproductions of the fourth verification round (Q6), each written before its fix: records at stops or routes the
 * backend does not know (M1), and honest cards judged by a fare table changed after the ride (M2).
 */
@Import(SpecClockConfig.class)
class FourthRoundApiTest extends ApiTestSupport {

    private static final int PENALTY = CardConstants.FLAG_PENALTY;

    @Autowired
    private MutableClock clock;

    @AfterEach
    void resetClock() {
        clock.reset();
    }

    private JsonNode txAt(Card c, long counter) throws Exception {
        for (JsonNode t : get(ADMIN, "/api/transactions/card/" + c.id()).expect(200).body()) {
            if (t.path("txCounter").asLong() == counter) {
                return t;
            }
        }
        throw new AssertionError("no tx " + counter);
    }

    private String anomaly(Card c, long counter) throws Exception {
        JsonNode a = txAt(c, counter).path("anomaly");
        return a.isNull() ? null : a.asText();
    }

    private String banSource(Card c) throws Exception {
        JsonNode e = blacklistEntry(c.id());
        return e == null ? null : e.path("source").asText();
    }

    private static boolean has(String anomaly, String code) {
        return anomaly != null && List.of(anomaly.split(",")).contains(code);
    }

    private List<JsonNode> trips(Card c) throws Exception {
        List<JsonNode> result = new ArrayList<>();
        get(ADMIN, "/api/trips?cardId=" + c.id()).expect(200).at("items").forEach(result::add);
        return result;
    }

    private JsonNode trip(Card c, int route) throws Exception {
        return trips(c).stream().filter(t -> t.path("routeId").asInt() == route).findFirst()
                .orElseThrow(() -> new AssertionError("no trip on route " + route));
    }

    private static Map<String, Object> route(int id, String mode, long base, long perStation, long max,
                                             int... stations) {
        Map<String, Object> m = new HashMap<>(Map.of("routeId", id, "code", "Q" + id, "name", "Tuyến Q6 " + id,
                "mode", mode, "baseFare", base, "farePerStation", perStation, "maxFare", max,
                "monthlyPassPrice", 100_000));
        List<Map<String, Object>> list = new ArrayList<>();
        for (int i = 0; i < stations.length; i++) {
            list.add(Map.of("stationId", stations[i], "sequenceOrder", i + 1, "name", "Trạm " + stations[i]));
        }
        m.put("stations", list);
        return m;
    }

    private int newRoute(String mode, long base, long perStation, long max, int... stations) throws Exception {
        int id = newRouteId();
        post(ADMIN, "/api/routes", route(id, mode, base, perStation, max, stations)).expect(200);
        return id;
    }

    // ------------------------------------------------------------------ M1: unknown stops and routes

    /** A1: a tap-out at a stop the route never had closes the trip for free unless it is caught. */
    @Test
    void tapOutAtAnUnknownStopIsFraud() throws Exception {
        Card c = activeCard();
        topUp(c, 1, 100_000, 100_000).expect(200);                                             // #1
        LocalDateTime t = RECENT.plusMinutes(1);
        tx(c, 2, TxType.TAP_IN, 0, 100_000, 86, 8601, t, 0).expect(200);                       // #2 real
        String a3 = tx(c, 3, TxType.TAP_OUT, 0, 100_000, 86, 9999, t.plusMinutes(10), 0).expect(200)
                .text("anomaly");                                                              // #3 no such stop
        tx(c, 4, TxType.TAP_IN, 7_000, 93_000, 1, 101, t.plusMinutes(20), 0).expect(200);      // #4
        assertTrue(has(a3, "UNKNOWN_STOP"), "#3 " + a3);
        assertEquals("FRAUD", banSource(c));
        // the unknown stop does not close the distance trip as a completed free ride
        JsonNode trip86 = trip(c, 86);
        assertTrue(!"COMPLETED".equals(trip86.path("status").asText()), "trip 86: " + trip86);
        assertTrue(audit("FRAUD_DETECTED", c.id()) != null);
    }

    /** A2: a tap-in on a route that does not exist, with a zero "penalty" for the open distance trip. */
    @Test
    void tapInOnAnUnknownRouteIsFraudAndItsPenaltyIsChecked() throws Exception {
        Card c = activeCard();
        topUp(c, 1, 100_000, 100_000).expect(200);
        LocalDateTime t = RECENT.plusMinutes(1);
        tx(c, 2, TxType.TAP_IN, 0, 100_000, 86, 8601, t, 0).expect(200);
        String a3 = tx(c, 3, TxType.TAP_IN, 0, 100_000, 999, 9901, t.plusMinutes(10), PENALTY).expect(200)
                .text("anomaly");
        assertTrue(has(a3, "UNKNOWN_STOP"), "#3 " + a3);
        assertTrue(has(a3, "FARE_MISMATCH"), "penalty 0 for an open trip on 86: " + a3);
        assertEquals("FRAUD", banSource(c));
    }

    /** A3: a tap-in at a stop the route does not have, then a free tap-out. */
    @Test
    void boardingAtAnUnknownStopIsFraud() throws Exception {
        Card c = activeCard();
        topUp(c, 1, 100_000, 100_000).expect(200);
        LocalDateTime t = RECENT.plusMinutes(1);
        String a2 = tx(c, 2, TxType.TAP_IN, 0, 100_000, 86, 9999, t, 0).expect(200).text("anomaly");
        String a3 = tx(c, 3, TxType.TAP_OUT, 0, 100_000, 86, 8607, t.plusMinutes(10), 0).expect(200)
                .text("anomaly");
        assertTrue(has(a2, "UNKNOWN_STOP"), "#2 " + a2);
        assertTrue(has(a3, "UNKNOWN_STOP"), "#3 boarded at an unknown stop: " + a3);
        assertEquals("FRAUD", banSource(c));
    }

    /** A stop of another route is not a stop of this one. */
    @Test
    void stopOfAnotherRouteIsUnknown() throws Exception {
        Card c = activeCard();
        topUp(c, 1, 100_000, 100_000).expect(200);
        String a2 = tx(c, 2, TxType.TAP_IN, 7_000, 93_000, 1, 3201, RECENT.plusMinutes(1), 0).expect(200)
                .text("anomaly");
        assertTrue(has(a2, "UNKNOWN_STOP"), "#2 " + a2);
        assertEquals("FRAUD", banSource(c));
    }

    /** A station that only existed in a configuration retired more than 30 days before the ride is unknown. */
    @Test
    void stopRetiredMoreThanThirtyDaysBeforeTheRideIsUnknown() throws Exception {
        clock.freezeAt(LocalDateTime.now().minusDays(40));
        String admin = login(ADMIN, ADMIN + "123").expect(200).text("token");
        int id = newRouteId();
        callWithToken(admin, HttpMethod.POST, "/api/routes", route(id, "FLAT", 6_000, 0, 6_000, 1, 2, 3)).expect(200);
        callWithToken(admin, HttpMethod.PUT, "/api/routes/" + id, route(id, "FLAT", 6_000, 0, 6_000, 1, 2))
                .expect(200);
        clock.reset();

        Card c = activeCard();
        topUp(c, 1, 100_000, 100_000).expect(200);
        String a2 = tx(c, 2, TxType.TAP_IN, 6_000, 94_000, id, 3, RECENT.plusMinutes(1), 0).expect(200)
                .text("anomaly");
        assertTrue(has(a2, "UNKNOWN_STOP"), "#2 " + a2);
        assertEquals("FRAUD", banSource(c));

        Card d = activeCard();
        topUp(d, 1, 100_000, 100_000).expect(200);
        assertNull(tx(d, 2, TxType.TAP_IN, 6_000, 94_000, id, 2, RECENT.plusMinutes(1), 0).expect(200)
                .text("anomaly"));
        assertNull(blacklistEntry(d.id()));
    }

    // ------------------------------------------------------------------ M2: fare changes

    /** D1: the terminal still charged the old flat fare after the admin raised it. */
    @Test
    void priceRaiseDoesNotFlagAnHonestCard() throws Exception {
        int id = newRoute("FLAT", 7_000, 0, 7_000, 1, 2);
        Card c = activeCard();
        topUp(c, 1, 100_000, 100_000).expect(200);
        LocalDateTime t = RECENT.plusMinutes(1);
        tx(c, 2, TxType.TAP_IN, 7_000, 93_000, id, 1, t, 0).expect(200);
        put(ADMIN, "/api/routes/" + id, route(id, "FLAT", 8_000, 0, 8_000, 1, 2)).expect(200);
        assertNull(tx(c, 3, TxType.TAP_IN, 7_000, 86_000, id, 1, t.plusMinutes(5), 0).expect(200).text("anomaly"));
        // a terminal that already has the new fare is right too
        assertNull(tx(c, 4, TxType.TAP_IN, 8_000, 78_000, id, 2, t.plusMinutes(6), 0).expect(200).text("anomaly"));
        assertNull(blacklistEntry(c.id()));
        // the API still shows only the current configuration
        assertEquals(8_000, get(TERMINAL, "/api/fares/quote?routeId=" + id).expect(200).num("fare"));

        // less than every fare in force is still fraud
        Card d = activeCard();
        topUp(d, 1, 100_000, 100_000).expect(200);
        String a2 = tx(d, 2, TxType.TAP_IN, 6_000, 94_000, id, 1, t.plusMinutes(7), 0).expect(200).text("anomaly");
        assertTrue(has(a2, "FARE_MISMATCH"), "#2 " + a2);
        assertEquals("FRAUD", banSource(d));
    }

    /** A cut fare: the record charged at the old, higher fare arrives after the change. */
    @Test
    void priceCutThenLateRecordAtTheOldFareIsNotFlagged() throws Exception {
        int id = newRoute("FLAT", 8_000, 0, 8_000, 1, 2);
        Card c = activeCard();
        topUp(c, 1, 100_000, 100_000).expect(200);
        LocalDateTime t = RECENT.plusMinutes(1);
        // #2 tapped offline at 8,000 before the cut
        put(ADMIN, "/api/routes/" + id, route(id, "FLAT", 7_000, 0, 7_000, 1, 2)).expect(200);
        assertNull(tx(c, 2, TxType.TAP_IN, 8_000, 92_000, id, 1, t, 0).expect(200).text("anomaly"));
        assertNull(blacklistEntry(c.id()));
    }

    /** A station added to the route can be tapped at, and distance fares count it. */
    @Test
    void newStationCanBeUsed() throws Exception {
        int id = newRoute("DISTANCE", 5_000, 1_000, 12_000, 1, 2);
        put(ADMIN, "/api/routes/" + id, route(id, "DISTANCE", 5_000, 1_000, 12_000, 1, 2, 3)).expect(200);
        Card c = activeCard();
        topUp(c, 1, 100_000, 100_000).expect(200);
        LocalDateTime t = RECENT.plusMinutes(1);
        assertNull(tx(c, 2, TxType.TAP_IN, 0, 100_000, id, 1, t, 0).expect(200).text("anomaly"));
        assertNull(tx(c, 3, TxType.TAP_OUT, 7_000, 93_000, id, 3, t.plusMinutes(10), 0).expect(200).text("anomaly"));
        assertNull(blacklistEntry(c.id()));
    }

    /** A route deleted before anyone used it, while an offline terminal kept selling rides on it. */
    @Test
    void deletedRouteStillPricesOfflineRidesInTheWindow() throws Exception {
        int id = newRoute("DISTANCE", 4_000, 1_000, 9_000, 1, 2, 3);
        delete(ADMIN, "/api/routes/" + id).expect(204);
        delete(ADMIN, "/api/routes/" + id).expect(404);
        for (JsonNode r : get(TERMINAL, "/api/routes").expect(200).body()) {
            assertTrue(r.path("routeId").asInt() != id, "deleted route listed");
        }
        Card c = activeCard();
        topUp(c, 1, 100_000, 100_000).expect(200);
        LocalDateTime t = RECENT.plusMinutes(1);
        assertNull(tx(c, 2, TxType.TAP_IN, 0, 100_000, id, 1, t, 0).expect(200).text("anomaly"));
        assertNull(tx(c, 3, TxType.TAP_OUT, 6_000, 94_000, id, 3, t.plusMinutes(10), 0).expect(200).text("anomaly"));
        assertNull(blacklistEntry(c.id()));
        JsonNode trip = trip(c, id);
        assertEquals("COMPLETED", trip.path("status").asText());
        assertEquals(6_000, trip.path("fare").asLong());
    }

    /** Q5 gap rule: the cheapest tap-out is judged by the fares in force around the ride, not today's. */
    @Test
    void gapRuleUsesTheFareInForceAtTheRide() throws Exception {
        int id = newRoute("DISTANCE", 5_000, 1_000, 12_000, 1, 2, 3);
        Card c = activeCard();
        topUp(c, 1, 100_000, 100_000).expect(200);
        LocalDateTime t = RECENT.plusMinutes(1);
        tx(c, 2, TxType.TAP_IN, 0, 100_000, id, 1, t, 0).expect(200);
        put(ADMIN, "/api/routes/" + id, route(id, "DISTANCE", 6_000, 1_000, 12_000, 1, 2, 3)).expect(200);
        // #3 tap-out 1 -> 1 at the old base fare 5,000, not delivered yet
        assertEquals("COUNTER_GAP", tx(c, 4, TxType.TAP_IN, 7_000, 88_000, 1, 101, t.plusMinutes(5), 0)
                .expect(200).text("anomaly"));
        assertNull(blacklistEntry(c.id()));
        assertNull(tx(c, 3, TxType.TAP_OUT, 5_000, 95_000, id, 1, t.plusMinutes(3), 0).expect(200).text("anomaly"));
        assertNull(anomaly(c, 4));
        assertNull(blacklistEntry(c.id()));
    }

    /** The penalty for a forgotten tap-out at the maximum fare in force when the terminal charged it. */
    @Test
    void penaltyAtTheOldMaximumFareIsNotFlagged() throws Exception {
        int id = newRoute("DISTANCE", 5_000, 1_000, 12_000, 1, 2, 3);
        Card c = activeCard();
        topUp(c, 1, 100_000, 100_000).expect(200);
        LocalDateTime t = RECENT.plusMinutes(1);
        tx(c, 2, TxType.TAP_IN, 0, 100_000, id, 1, t, 0).expect(200);
        put(ADMIN, "/api/routes/" + id, route(id, "DISTANCE", 5_000, 1_000, 15_000, 1, 2, 3)).expect(200);
        assertNull(tx(c, 3, TxType.TAP_IN, 19_000, 81_000, 1, 101, t.plusMinutes(5), PENALTY).expect(200)
                .text("anomaly"));
        assertNull(blacklistEntry(c.id()));
        // a penalty below every maximum fare in force is still fraud
        Card d = activeCard();
        topUp(d, 1, 100_000, 100_000).expect(200);
        tx(d, 2, TxType.TAP_IN, 0, 100_000, id, 1, t, 0).expect(200);
        assertTrue(has(tx(d, 3, TxType.TAP_IN, 10_000, 90_000, 1, 101, t.plusMinutes(5), PENALTY).expect(200)
                .text("anomaly"), "FARE_MISMATCH"));
        assertEquals("FRAUD", banSource(d));
    }
}
