package com.buscard.backend;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.buscard.backend.spec.MutableClock;
import com.buscard.backend.spec.SpecClockConfig;
import com.buscard.common.CardConstants;
import com.buscard.common.CardConstants.Category;
import com.buscard.common.CardConstants.TxType;
import com.fasterxml.jackson.databind.JsonNode;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpMethod;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Reproductions of the fifth verification round (Q7), each written before its fix: records dated back past the
 * reconciliation windows (N1), a trip whose stops only exist in different route configurations (N2), the trip kind
 * on a route that changed its charging mode (N3), and route codes of deleted or re-created routes in reports (N5).
 */
@Import(SpecClockConfig.class)
class FifthRoundApiTest extends ApiTestSupport {

    private static final int PENALTY = CardConstants.FLAG_PENALTY;

    @Autowired
    private MutableClock clock;
    @Autowired
    private JdbcTemplate jdbc;

    @AfterEach
    void resetClock() {
        clock.reset();
    }

    // ------------------------------------------------------------------ helpers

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

    private static Map<String, Object> route(int id, String code, String mode, long base, long perStation, long max,
                                             int... stations) {
        Map<String, Object> m = new HashMap<>(Map.of("routeId", id, "code", code, "name", "Tuyến Q7 " + id,
                "mode", mode, "baseFare", base, "farePerStation", perStation, "maxFare", max,
                "monthlyPassPrice", 100_000));
        List<Map<String, Object>> list = new ArrayList<>();
        for (int i = 0; i < stations.length; i++) {
            list.add(Map.of("stationId", stations[i], "sequenceOrder", i + 1, "name", "Trạm " + stations[i]));
        }
        m.put("stations", list);
        return m;
    }

    private static Map<String, Object> route(int id, String mode, long base, long perStation, long max,
                                             int... stations) {
        return route(id, "R" + id, mode, base, perStation, max, stations);
    }

    /** An admin token issued with the clock at {@code when}; the clock stays there until reset. */
    private String adminAt(LocalDateTime when) throws Exception {
        clock.freezeAt(when);
        return login(ADMIN, ADMIN + "123").expect(200).text("token");
    }

    /** A route created at {@code created} and changed to {@code v2} at {@code changed}. */
    private int routeChangedAt(LocalDateTime created, LocalDateTime changed, Map<String, Object> v1,
                               Map<String, Object> v2) throws Exception {
        int id = (Integer) v1.get("routeId");
        callWithToken(adminAt(created), HttpMethod.POST, "/api/routes", v1).expect(200);
        callWithToken(adminAt(changed), HttpMethod.PUT, "/api/routes/" + id, v2).expect(200);
        clock.reset();
        return id;
    }

    private static LocalDateTime now() {
        return LocalDateTime.now().truncatedTo(ChronoUnit.MINUTES);
    }

    private long fare86(Category category, int from, int to) throws Exception {
        return get(TERMINAL, "/api/fares/quote?routeId=86&category=" + category + "&fromStationId=" + from
                + "&toStationId=" + to).expect(200).num("fare");
    }

    // ------------------------------------------------------------------ N1: backdated record time

    /** Distance fares raised 40 days ago; the tap-out is dated 45 days back to be priced by the old table. */
    @Test
    void backdatedTapOutAtTheOldFareIsFraud() throws Exception {
        int id = newRouteId();
        routeChangedAt(now().minusDays(60), now().minusDays(40),
                route(id, "DISTANCE", 5_000, 1_000, 12_000, 1, 2, 3, 4, 5),
                route(id, "DISTANCE", 6_000, 1_500, 15_000, 1, 2, 3, 4, 5));
        LocalDateTime t = RECENT.plusMinutes(1);

        Card c = activeCard();
        topUp(c, 1, 100_000, 100_000).expect(200);
        tx(c, 2, TxType.TAP_IN, 0, 100_000, id, 1, t, 0).expect(200);
        String a3 = tx(c, 3, TxType.TAP_OUT, 9_000, 91_000, id, 5, now().minusDays(45), 0).expect(200)
                .text("anomaly");
        assertTrue(has(a3, "FARE_MISMATCH"), "#3 " + a3);
        assertTrue(has(a3, "TIME_REGRESSION"), "#3 " + a3);
        assertEquals("FRAUD", banSource(c));
        assertNotNull(audit("TIME_REGRESSION", c.id()));
        // the trip and its revenue still use the time in the record
        JsonNode trip = trip(c, id);
        assertEquals(now().minusDays(45).toString(), trip.path("alightTime").asText().substring(0, 16));

        // control: the same fare with an honest time
        Card d = activeCard();
        topUp(d, 1, 100_000, 100_000).expect(200);
        tx(d, 2, TxType.TAP_IN, 0, 100_000, id, 1, t, 0).expect(200);
        String b3 = tx(d, 3, TxType.TAP_OUT, 9_000, 91_000, id, 5, t.plusMinutes(20), 0).expect(200).text("anomaly");
        assertTrue(has(b3, "FARE_MISMATCH"), "#3 " + b3);
        assertFalse(has(b3, "TIME_REGRESSION"), "#3 " + b3);
        assertEquals("FRAUD", banSource(d));
    }

    /** A backdated tap-in pays the forgotten trip's penalty at the maximum fare of the old table. */
    @Test
    void backdatedPenaltyAtTheOldMaximumIsFraud() throws Exception {
        int id = newRouteId();
        routeChangedAt(now().minusDays(60), now().minusDays(40),
                route(id, "DISTANCE", 5_000, 1_000, 12_000, 1, 2, 3, 4, 5),
                route(id, "DISTANCE", 6_000, 1_500, 15_000, 1, 2, 3, 4, 5));
        LocalDateTime t = RECENT.plusMinutes(1);
        Card c = activeCard();
        topUp(c, 1, 100_000, 100_000).expect(200);
        tx(c, 2, TxType.TAP_IN, 0, 100_000, id, 1, t, 0).expect(200);
        String a3 = tx(c, 3, TxType.TAP_IN, 7_000 + 12_000, 81_000, 1, 101, now().minusDays(45), PENALTY)
                .expect(200).text("anomaly");
        assertTrue(has(a3, "FARE_MISMATCH"), "#3 " + a3);
        assertTrue(has(a3, "TIME_REGRESSION"), "#3 " + a3);
        assertEquals("FRAUD", banSource(c));
        // the penalty is the new maximum when the record is honest
        Card d = activeCard();
        topUp(d, 1, 100_000, 100_000).expect(200);
        tx(d, 2, TxType.TAP_IN, 0, 100_000, id, 1, t, 0).expect(200);
        assertNull(tx(d, 3, TxType.TAP_IN, 7_000 + 15_000, 78_000, 1, 101, t.plusMinutes(30), PENALTY)
                .expect(200).text("anomaly"));
        assertNull(blacklistEntry(d.id()));
    }

    /** A student downgraded 60 days ago: a tap-out dated 61 days back at the student fare. */
    @Test
    void backdatedTapOutDoesNotBringBackAnOldCategory() throws Exception {
        long normal = fare86(Category.NORMAL, 8601, 8607);
        LocalDateTime t = RECENT.plusMinutes(1);
        Card c = downgradedStudent();
        tx(c, 2, TxType.TAP_IN, 0, 100_000, 86, 8601, t, 0).expect(200);
        String a3 = tx(c, 3, TxType.TAP_OUT, normal / 2, 100_000 - normal / 2, 86, 8607, now().minusDays(61), 0)
                .expect(200).text("anomaly");
        assertTrue(has(a3, "FARE_MISMATCH"), "#3 " + a3);
        assertTrue(has(a3, "TIME_REGRESSION"), "#3 " + a3);
        assertEquals("FRAUD", banSource(c));

        // the normal fare with the same backdated time is right: only a flag for the time
        Card d = downgradedStudent();
        tx(d, 2, TxType.TAP_IN, 0, 100_000, 86, 8601, t, 0).expect(200);
        assertEquals("TIME_REGRESSION", tx(d, 3, TxType.TAP_OUT, normal, 100_000 - normal, 86, 8607,
                now().minusDays(61), 0).expect(200).text("anomaly"));
        assertNull(blacklistEntry(d.id()));
    }

    private Card downgradedStudent() throws Exception {
        Card c = activeCard(Category.STUDENT);
        topUp(c, 1, 100_000, 100_000).expect(200);
        put(ADMIN, "/api/passengers/" + c.passengerId(), passengerBody("Nguyễn Văn A", Category.NORMAL)).expect(200);
        jdbc.update("update card_category_history set since = ? where card_id = ? and category = ?",
                Timestamp.from(Instant.now().minus(400, ChronoUnit.DAYS)), c.id(), "STUDENT");
        jdbc.update("update card_category_history set since = ? where card_id = ? and category = ?",
                Timestamp.from(Instant.now().minus(60, ChronoUnit.DAYS)), c.id(), "NORMAL");
        return c;
    }

    /** Terminal clocks a little off: a record a few minutes or hours older than the one before it is fine. */
    @Test
    void honestClockSkewIsNotFlagged() throws Exception {
        long fare = fare86(Category.NORMAL, 8601, 8603);
        LocalDateTime t = RECENT.plusMinutes(1);
        Card c = activeCard();
        topUp(c, 1, 100_000, 100_000).expect(200);
        assertNull(tx(c, 2, TxType.TAP_IN, 0, 100_000, 86, 8601, t, 0).expect(200).text("anomaly"));
        // tap-out on a bus whose clock is 5 minutes behind the one at boarding
        assertNull(tx(c, 3, TxType.TAP_OUT, fare, 100_000 - fare, 86, 8603, t.minusMinutes(5), 0).expect(200)
                .text("anomaly"));
        // a terminal 23 hours behind
        assertNull(tx(c, 4, TxType.TAP_IN, 7_000, 93_000 - fare, 1, 101, t.minusHours(23), 0).expect(200)
                .text("anomaly"));
        assertNull(blacklistEntry(c.id()));
        assertEquals("COMPLETED", trip(c, 86).path("status").asText());
        // more than 24 hours behind is flagged, but a right fare is not fraud
        assertEquals("TIME_REGRESSION", tx(c, 5, TxType.TAP_IN, 7_000, 86_000 - fare, 1, 101, t.minusHours(25), 0)
                .expect(200).text("anomaly"));
        assertNull(blacklistEntry(c.id()));
    }

    /** The same skewed rides arriving out of order end the same way. */
    @Test
    void honestClockSkewArrivingOutOfOrderIsNotFlagged() throws Exception {
        long fare = fare86(Category.NORMAL, 8601, 8603);
        LocalDateTime t = RECENT.plusMinutes(1);
        Card c = activeCard();
        topUp(c, 1, 100_000, 100_000).expect(200);
        tx(c, 3, TxType.TAP_OUT, fare, 100_000 - fare, 86, 8603, t.minusMinutes(5), 0).expect(200);
        tx(c, 2, TxType.TAP_IN, 0, 100_000, 86, 8601, t, 0).expect(200);
        assertNull(anomaly(c, 2));
        assertNull(anomaly(c, 3));
        assertNull(blacklistEntry(c.id()));
        JsonNode trip = trip(c, 86);
        assertEquals("COMPLETED", trip.path("status").asText());
        assertEquals(fare, trip.path("fare").asLong());
    }

    /**
     * A backdated tap-out arriving before the records ahead of it is judged by its own time; once an earlier record
     * arrives, it is judged again by the later time.
     */
    @Test
    void lateEarlierRecordMovesTheReconciliationTime() throws Exception {
        int id = newRouteId();
        routeChangedAt(now().minusDays(60), now().minusDays(40),
                route(id, "DISTANCE", 5_000, 1_000, 12_000, 1, 2, 3, 4, 5),
                route(id, "DISTANCE", 6_000, 1_500, 15_000, 1, 2, 3, 4, 5));
        LocalDateTime t = RECENT.plusMinutes(1);
        Card c = activeCard();
        // #3 first: nothing earlier is known, so its own time decides, and the old table priced it
        String a3 = tx(c, 3, TxType.TAP_OUT, 9_000, 91_000, id, 5, now().minusDays(45), 0).expect(200)
                .text("anomaly");
        assertFalse(has(a3, "TIME_REGRESSION"), "#3 " + a3);
        assertNull(blacklistEntry(c.id()));
        // the tap-in of today arrives: #3 is judged again around today
        tx(c, 2, TxType.TAP_IN, 0, 100_000, id, 1, t, 0).expect(200);
        String again = anomaly(c, 3);
        assertTrue(has(again, "FARE_MISMATCH"), "#3 " + again);
        assertTrue(has(again, "TIME_REGRESSION"), "#3 " + again);
        assertEquals("FRAUD", banSource(c));
    }

    /** Stop 4 replaced 40 days ago: a tap-out at it dated back to just after the change is still at an unknown stop. */
    @Test
    void backdatingDoesNotBringBackARetiredStop() throws Exception {
        int id = newRouteId();
        routeChangedAt(now().minusDays(60), now().minusDays(40),
                route(id, "DISTANCE", 5_000, 1_000, 12_000, 1, 2, 3, 4),
                route(id, "DISTANCE", 5_000, 1_000, 12_000, 1, 2, 3, 5));
        LocalDateTime t = RECENT.plusMinutes(1);
        Card c = activeCard();
        topUp(c, 1, 100_000, 100_000).expect(200);
        tx(c, 2, TxType.TAP_IN, 0, 100_000, id, 5, t, 0).expect(200);
        String a3 = tx(c, 3, TxType.TAP_OUT, 0, 100_000, id, 4, now().minusDays(40).plusHours(1), 0).expect(200)
                .text("anomaly");
        assertTrue(has(a3, "UNKNOWN_STOP"), "#3 " + a3);
        assertTrue(has(a3, "TIME_REGRESSION"), "#3 " + a3);
        assertEquals("FRAUD", banSource(c));
        assertTrue(!"COMPLETED".equals(trip(c, id).path("status").asText()));
    }

    /** A pass that expired 10 days ago: a ride dated back into its validity after a ride of today. */
    @Test
    void backdatingDoesNotRideOnAnExpiredPass() throws Exception {
        LocalDateTime bought = now().minusDays(40);
        Card c = activeCard();
        authorizeTopUp(c, 500_000, bought.minusHours(1));
        tx(c, 1, TxType.TOP_UP, 500_000, 500_000, 0, 0, bought.minusHours(1), 0).expect(200);
        signPass(KIOSK, c, 1, 1, bought.toLocalDate().plusDays(30), 140_000, bought, null).expect(200);
        tx(c, 2, TxType.BUY_PASS, 140_000, 360_000, 1, 0, bought, 1).expect(200);
        LocalDateTime t = RECENT.plusMinutes(1);
        assertNull(tx(c, 3, TxType.TAP_IN, 7_000, 353_000, 1, 101, t, 0).expect(200).text("anomaly"));
        String a4 = tx(c, 4, TxType.TAP_IN, 0, 353_000, 1, 101, now().minusDays(15), CardConstants.FLAG_PASS_USED)
                .expect(200).text("anomaly");
        assertTrue(has(a4, "PASS_NOT_FOUND"), "#4 " + a4);
        assertTrue(has(a4, "TIME_REGRESSION"), "#4 " + a4);
        assertEquals("FRAUD", banSource(c));

        // control: the same ride dated honestly within the pass, with nothing later before it
        Card d = activeCard();
        authorizeTopUp(d, 500_000, bought.minusHours(1));
        tx(d, 1, TxType.TOP_UP, 500_000, 500_000, 0, 0, bought.minusHours(1), 0).expect(200);
        signPass(KIOSK, d, 1, 1, bought.toLocalDate().plusDays(30), 140_000, bought, null).expect(200);
        tx(d, 2, TxType.BUY_PASS, 140_000, 360_000, 1, 0, bought, 1).expect(200);
        assertNull(tx(d, 3, TxType.TAP_IN, 0, 360_000, 1, 101, now().minusDays(15), CardConstants.FLAG_PASS_USED)
                .expect(200).text("anomaly"));
        assertNull(blacklistEntry(d.id()));
    }

    /**
     * A record dated in the future counts only up to when it was received, so the honest records after it are not
     * flagged {@code TIME_REGRESSION} nor judged around the future date.
     */
    @Test
    void aFutureDatedRecordDoesNotDragTheRecordsAfterIt() throws Exception {
        LocalDateTime t = RECENT.plusMinutes(1);
        Card c = activeCard();
        topUp(c, 1, 100_000, 100_000).expect(200);
        assertEquals("FUTURE_TIME", tx(c, 2, TxType.TAP_IN, 7_000, 93_000, 1, 101, now().plusYears(1), 0)
                .expect(200).text("anomaly"));
        assertNull(tx(c, 3, TxType.TAP_IN, 7_000, 86_000, 1, 101, t.plusMinutes(30), 0).expect(200)
                .text("anomaly"));
        assertNull(blacklistEntry(c.id()));
    }

    // ------------------------------------------------------------------ N2: stops in different configurations

    /** Stop 4 was replaced by stop 5: boarding at the new stop and leaving at the old one, for nothing. */
    @Test
    void tripAcrossTwoConfigurationsForFreeIsFraud() throws Exception {
        int id = newRouteId();
        post(ADMIN, "/api/routes", route(id, "DISTANCE", 5_000, 1_000, 12_000, 1, 2, 3, 4)).expect(200);
        put(ADMIN, "/api/routes/" + id, route(id, "DISTANCE", 5_000, 1_000, 12_000, 1, 2, 3, 5)).expect(200);
        LocalDateTime t = RECENT.plusMinutes(1);

        Card c = activeCard();
        topUp(c, 1, 100_000, 100_000).expect(200);
        assertNull(tx(c, 2, TxType.TAP_IN, 0, 100_000, id, 5, t, 0).expect(200).text("anomaly"));
        String a3 = tx(c, 3, TxType.TAP_OUT, 0, 100_000, id, 4, t.plusMinutes(20), 0).expect(200).text("anomaly");
        assertTrue(has(a3, "FARE_MISMATCH"), "#3 " + a3);
        assertFalse(has(a3, "UNKNOWN_STOP"), "#3 " + a3);
        assertEquals("FRAUD", banSource(c));
        JsonNode trip = trip(c, id);
        assertEquals("COMPLETED", trip.path("status").asText(), "the trip is closed: " + trip);
        assertEquals(4, trip.path("alightStation").asInt());

        // old stop to new stop
        Card d = activeCard();
        topUp(d, 1, 100_000, 100_000).expect(200);
        tx(d, 2, TxType.TAP_IN, 0, 100_000, id, 4, t, 0).expect(200);
        String b3 = tx(d, 3, TxType.TAP_OUT, 0, 100_000, id, 5, t.plusMinutes(20), 0).expect(200).text("anomaly");
        assertTrue(has(b3, "FARE_MISMATCH"), "#3 " + b3);
        assertEquals("FRAUD", banSource(d));

        // below the cheapest tap-out (one stop: 6,000) is fraud too
        Card e = activeCard();
        topUp(e, 1, 100_000, 100_000).expect(200);
        tx(e, 2, TxType.TAP_IN, 0, 100_000, id, 5, t, 0).expect(200);
        tx(e, 3, TxType.TAP_OUT, 5_999, 94_001, id, 4, t.plusMinutes(20), 0).expect(200);
        assertEquals("FRAUD", banSource(e));
    }

    /** A fare some configuration could charge for a tap-out is accepted. */
    @Test
    void tripAcrossTwoConfigurationsAtAPossibleFareIsAccepted() throws Exception {
        int id = newRouteId();
        post(ADMIN, "/api/routes", route(id, "DISTANCE", 5_000, 1_000, 12_000, 1, 2, 3, 4)).expect(200);
        put(ADMIN, "/api/routes/" + id, route(id, "DISTANCE", 5_000, 1_000, 12_000, 1, 2, 3, 5)).expect(200);
        LocalDateTime t = RECENT.plusMinutes(1);
        for (long fare : new long[] {6_000, 8_000}) {
            Card c = activeCard();
            topUp(c, 1, 100_000, 100_000).expect(200);
            tx(c, 2, TxType.TAP_IN, 0, 100_000, id, 5, t, 0).expect(200);
            assertNull(tx(c, 3, TxType.TAP_OUT, fare, 100_000 - fare, id, 4, t.plusMinutes(20), 0).expect(200)
                    .text("anomaly"), "fare " + fare);
            assertNull(blacklistEntry(c.id()));
            assertEquals("COMPLETED", trip(c, id).path("status").asText());
        }
        // a fare no configuration can charge is flagged, but above the cheapest it is not fraud
        Card d = activeCard();
        topUp(d, 1, 100_000, 100_000).expect(200);
        tx(d, 2, TxType.TAP_IN, 0, 100_000, id, 5, t, 0).expect(200);
        assertEquals("FARE_MISMATCH", tx(d, 3, TxType.TAP_OUT, 6_500, 93_500, id, 4, t.plusMinutes(20), 0)
                .expect(200).text("anomaly"));
        assertNull(blacklistEntry(d.id()));
    }

    /** A route deleted and created again with other stops. */
    @Test
    void tripAcrossADeletedAndRecreatedRouteForFreeIsFraud() throws Exception {
        int id = newRouteId();
        post(ADMIN, "/api/routes", route(id, "DISTANCE", 5_000, 1_000, 12_000, 1, 2, 3)).expect(200);
        delete(ADMIN, "/api/routes/" + id).expect(204);
        post(ADMIN, "/api/routes", route(id, "DISTANCE", 5_000, 1_000, 12_000, 1, 7, 8)).expect(200);
        LocalDateTime t = RECENT.plusMinutes(1);
        Card c = activeCard();
        topUp(c, 1, 100_000, 100_000).expect(200);
        tx(c, 2, TxType.TAP_IN, 0, 100_000, id, 8, t, 0).expect(200);
        String a3 = tx(c, 3, TxType.TAP_OUT, 0, 100_000, id, 3, t.plusMinutes(20), 0).expect(200).text("anomaly");
        assertTrue(has(a3, "FARE_MISMATCH"), "#3 " + a3);
        assertFalse(has(a3, "UNKNOWN_STOP"), "#3 " + a3);
        assertEquals("FRAUD", banSource(c));
    }

    // ------------------------------------------------------------------ N3: the trip kind across a mode change

    /** Flat 7,000 changed to distance two hours ago; an offline terminal still sold a flat ride. */
    @Test
    void flatRideOnACachedTableBeforeAGapIsNotFraud() throws Exception {
        int id = newRouteId();
        routeChangedAt(now().minusDays(3), now().minusHours(2), route(id, "FLAT", 7_000, 0, 7_000, 1, 2, 3),
                route(id, "DISTANCE", 5_000, 1_000, 9_000, 1, 2, 3));
        LocalDateTime t = RECENT.plusMinutes(1);
        Card c = activeCard();
        topUp(c, 1, 100_000, 100_000).expect(200);
        assertNull(tx(c, 2, TxType.TAP_IN, 7_000, 93_000, id, 1, t, 0).expect(200).text("anomaly"));
        authorizeTopUp(c, 50_000, t.plusMinutes(10));
        // #3 is the signed top-up, not delivered yet
        assertEquals("COUNTER_GAP", tx(c, 4, TxType.TAP_IN, 7_000, 136_000, 1, 101, t.plusMinutes(30), 0)
                .expect(200).text("anomaly"));
        assertNull(blacklistEntry(c.id()));
        assertNull(tx(c, 3, TxType.TOP_UP, 50_000, 143_000, 0, 0, t.plusMinutes(10), 0).expect(200).text("anomaly"));
        assertNull(anomaly(c, 4));
        assertNull(blacklistEntry(c.id()));
        JsonNode trip = trip(c, id);
        assertEquals("COMPLETED", trip.path("status").asText(), "flat ride: " + trip);
        assertEquals(7_000, trip.path("fare").asLong());
    }

    /** Without a gap: the flat ride is completed, not an unclosed distance trip. */
    @Test
    void flatRideOnACachedTableIsACompletedTrip() throws Exception {
        int id = newRouteId();
        routeChangedAt(now().minusDays(3), now().minusHours(2), route(id, "FLAT", 7_000, 0, 7_000, 1, 2, 3),
                route(id, "DISTANCE", 5_000, 1_000, 9_000, 1, 2, 3));
        LocalDateTime t = RECENT.plusMinutes(1);
        Card c = activeCard();
        topUp(c, 1, 100_000, 100_000).expect(200);
        assertNull(tx(c, 2, TxType.TAP_IN, 7_000, 93_000, id, 1, t, 0).expect(200).text("anomaly"));
        assertNull(tx(c, 3, TxType.TAP_IN, 7_000, 86_000, 1, 101, t.plusMinutes(30), 0).expect(200).text("anomaly"));
        assertNull(blacklistEntry(c.id()));
        assertEquals("COMPLETED", trip(c, id).path("status").asText());

        // a terminal that knows the change opens a distance trip with 0 and closes it at a distance fare
        Card d = activeCard();
        topUp(d, 1, 100_000, 100_000).expect(200);
        assertNull(tx(d, 2, TxType.TAP_IN, 0, 100_000, id, 1, t, 0).expect(200).text("anomaly"));
        assertEquals("OPEN", trip(d, id).path("status").asText());
        assertNull(tx(d, 3, TxType.TAP_OUT, 7_000, 93_000, id, 3, t.plusMinutes(10), 0).expect(200).text("anomaly"));
        JsonNode trip = trip(d, id);
        assertEquals("COMPLETED", trip.path("status").asText());
        assertEquals(2, trip.path("stops").asInt());
        assertNull(blacklistEntry(d.id()));
    }

    /** Distance changed to flat two hours ago; the card forgot to tap out of a distance trip on the old table. */
    @Test
    void forgottenTapOutOnTheOldDistanceTableIsPenalisedOnThatRoute() throws Exception {
        int id = newRouteId();
        routeChangedAt(now().minusDays(3), now().minusHours(2), route(id, "DISTANCE", 5_000, 1_000, 9_000, 1, 2, 3),
                route(id, "FLAT", 7_000, 0, 7_000, 1, 2, 3));
        LocalDateTime t = RECENT.plusMinutes(1);
        Card c = activeCard();
        topUp(c, 1, 100_000, 100_000).expect(200);
        assertNull(tx(c, 2, TxType.TAP_IN, 0, 100_000, id, 1, t, 0).expect(200).text("anomaly"));
        String a3 = tx(c, 3, TxType.TAP_IN, 7_000 + 9_000, 84_000, 1, 101, t.plusMinutes(30), PENALTY).expect(200)
                .text("anomaly");
        assertNull(a3, "#3 " + a3);
        assertNull(blacklistEntry(c.id()));
        JsonNode forgotten = trip(c, id);
        assertEquals("UNCLOSED", forgotten.path("status").asText());
        assertEquals(9_000, forgotten.path("penalty").asLong());
        assertEquals(7_000, trip(c, 1).path("fare").asLong());
        String day = t.toLocalDate().toString();
        JsonNode rev = get(ADMIN, "/api/reports/revenue?from=" + day + "&to=" + day + "&routeId=" + id).expect(200)
                .body();
        assertEquals(1, rev.size(), rev.toString());
        assertEquals(9_000, rev.get(0).path("penaltyRevenue").asLong());
        assertEquals(0, rev.get(0).path("fareRevenue").asLong());
    }

    // ------------------------------------------------------------------ N5: codes of deleted routes

    @Test
    void reportsShowTheCodeInForceAtTheRide() throws Exception {
        int id = newRouteId();
        LocalDateTime created = now().minusHours(5);
        callWithToken(adminAt(created), HttpMethod.POST, "/api/routes",
                route(id, "OLD" + id, "FLAT", 7_000, 0, 7_000, 1, 2)).expect(200);
        callWithToken(adminAt(created.plusHours(1)), HttpMethod.DELETE, "/api/routes/" + id, null).expect(204);
        clock.reset();
        // a ride sold offline before the deletion arrives afterwards
        LocalDateTime ride = created.plusMinutes(30);
        Card c = activeCard();
        authorizeTopUp(c, 100_000, ride.minusMinutes(5));
        tx(c, 1, TxType.TOP_UP, 100_000, 100_000, 0, 0, ride.minusMinutes(5), 0).expect(200);
        assertNull(tx(c, 2, TxType.TAP_IN, 7_000, 93_000, id, 1, ride, 0).expect(200).text("anomaly"));

        String day = ride.toLocalDate().toString();
        assertEquals("OLD" + id, trip(c, id).path("routeCode").asText(null));
        assertCodes(day, id, "OLD" + id);

        // the route id is used again for another route: old data keep their code
        LocalDateTime recreated = now().minusMinutes(30);
        callWithToken(adminAt(recreated), HttpMethod.POST, "/api/routes",
                route(id, "NEW" + id, "FLAT", 9_000, 0, 9_000, 1, 2)).expect(200);
        clock.reset();
        assertEquals("OLD" + id, trip(c, id).path("routeCode").asText(null));
        Card d = activeCard();
        topUp(d, 1, 100_000, 100_000).expect(200);
        LocalDateTime later = now().minusMinutes(10);
        assertNull(tx(d, 2, TxType.TAP_IN, 9_000, 91_000, id, 1, later, 0).expect(200).text("anomaly"));
        assertEquals("NEW" + id, trip(d, id).path("routeCode").asText(null));
        if (later.toLocalDate().equals(ride.toLocalDate())) {
            // both on one day: one row per code
            assertRows(get(ADMIN, "/api/reports/ridership?from=" + day + "&to=" + day + "&routeId=" + id).expect(200)
                    .body(), "rides", Map.of("OLD" + id, 1L, "NEW" + id, 1L));
            assertRows(get(ADMIN, "/api/reports/revenue?from=" + day + "&to=" + day + "&routeId=" + id).expect(200)
                    .body(), "fareRevenue", Map.of("OLD" + id, 7_000L, "NEW" + id, 9_000L));
        } else {
            assertCodes(day, id, "OLD" + id);
        }
    }

    private void assertCodes(String day, int id, String code) throws Exception {
        JsonNode rides = get(ADMIN, "/api/reports/ridership?from=" + day + "&to=" + day + "&routeId=" + id)
                .expect(200).body();
        assertEquals(1, rides.size(), rides.toString());
        assertEquals(code, rides.get(0).path("routeCode").asText(null), rides.toString());
        JsonNode rev = get(ADMIN, "/api/reports/revenue?from=" + day + "&to=" + day + "&routeId=" + id)
                .expect(200).body();
        assertEquals(1, rev.size(), rev.toString());
        assertEquals(code, rev.get(0).path("routeCode").asText(null), rev.toString());
    }

    private static void assertRows(JsonNode rows, String field, Map<String, Long> byCode) {
        Map<String, Long> actual = new HashMap<>();
        rows.forEach(r -> actual.merge(r.path("routeCode").asText(null), r.path(field).asLong(), Long::sum));
        assertEquals(byCode, actual, rows.toString());
    }
}
