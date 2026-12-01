package com.buscard.backend;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.buscard.common.CardConstants.TxType;
import com.fasterxml.jackson.databind.JsonNode;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class RouteApiTest extends ApiTestSupport {

    private static Map<String, Object> station(int id, int order, String name) {
        return Map.of("stationId", id, "sequenceOrder", order, "name", name);
    }

    private static Map<String, Object> route(int id) {
        Map<String, Object> m = new HashMap<>(Map.of("routeId", id, "code", "R" + id, "name", "Tuyến " + id,
                "mode", "DISTANCE", "baseFare", 5_000, "farePerStation", 1_000, "maxFare", 12_000,
                "monthlyPassPrice", 90_000));
        m.put("stations", List.of(station(1, 1, "Đầu"), station(2, 2, "Giữa"), station(3, 3, "Cuối")));
        return m;
    }

    private JsonNode find(int id) throws Exception {
        for (JsonNode r : get(TERMINAL, "/api/routes").expect(200).body()) {
            if (r.path("routeId").asInt() == id) {
                return r;
            }
        }
        return null;
    }

    @Test
    void seededRoutesAndQuotesKeepTheirShape() throws Exception {
        JsonNode r86 = find(86);
        assertEquals("DISTANCE", r86.path("mode").asText());
        assertEquals(7, r86.path("stations").size());
        assertEquals(8601, r86.path("stations").get(0).path("stationId").asInt());
        Reply q = get(TERMINAL, "/api/fares/quote?routeId=86&category=STUDENT&fromStationId=8601&toStationId=8603").expect(200);
        assertEquals(5_000, q.num("fare"));
        assertEquals(10_000, q.num("penalty"));
        assertEquals(140_000, get(KIOSK, "/api/passes/pricing?type=INTERLINE&category=STUDENT").expect(200).num("price"));
        get(KIOSK, "/api/passes/pricing?type=SINGLE_ROUTE").expect(400);
        get(KIOSK, "/api/fares/quote?routeId=64000").expect(404);
        get(KIOSK, "/api/fares/quote").expect(400);
    }

    @Test
    void createUpdateDelete() throws Exception {
        int id = newRouteId();
        Reply created = post(ADMIN, "/api/routes", route(id)).expect(200);
        assertEquals("R" + id, created.text("code"));
        assertEquals(7_000, get(TERMINAL, "/api/fares/quote?routeId=" + id + "&fromStationId=1&toStationId=3").num("fare"));

        Map<String, Object> change = route(id);
        change.put("baseFare", 6_000);
        change.put("stations", List.of(station(3, 2, "Cuối"), station(1, 1, "Đầu mới")));
        Reply updated = put(ADMIN, "/api/routes/" + id, change).expect(200);
        assertEquals(6_000, updated.num("baseFare"));
        assertEquals(2, updated.at("stations").size());
        assertEquals("Đầu mới", find(id).path("stations").get(0).path("name").asText());
        assertEquals(2, find(id).path("stations").size());

        delete(ADMIN, "/api/routes/" + id).expect(204);
        assertTrue(find(id) == null);
        delete(ADMIN, "/api/routes/" + id).expect(404);
        put(ADMIN, "/api/routes/" + id, change).expect(404);
        assertNotNull(audit("ROUTE_DELETE", String.valueOf(id)));
    }

    @Test
    void invalidRoutesAreRejected() throws Exception {
        int id = newRouteId();
        post(ADMIN, "/api/routes", route(1)).expect(409);
        Map<String, Object> sameCode = route(id);
        sameCode.put("code", "01");
        post(ADMIN, "/api/routes", sameCode).expect(409);
        String[] fields = {"routeId", "routeId", "name", "mode", "baseFare", "maxFare", "stations", "stations", "stations"};
        Object[] values = {0, 70_000, " ", "FREE", -1, 4_000, List.of(),
                List.of(station(1, 1, "A"), station(1, 2, "B")), List.of(station(1, 1, "A"), station(2, 1, "B"))};
        for (int i = 0; i < fields.length; i++) {
            Map<String, Object> bad = route(id);
            bad.put(fields[i], values[i]);
            post(ADMIN, "/api/routes", bad).expect(400);
        }
        assertTrue(find(id) == null);
    }

    @Test
    void usedRouteCannotBeDeletedOrRestructured() throws Exception {
        int id = newRouteId();
        post(ADMIN, "/api/routes", route(id)).expect(200);
        Card c = activeCard();
        topUp(c, 1, 50_000, 50_000).expect(200);
        tx(c, 2, TxType.TAP_IN, 0, 50_000, id, 2, LocalDateTime.now().minusHours(1), 0).expect(200);

        delete(ADMIN, "/api/routes/" + id).expect(409);
        Map<String, Object> mode = route(id);
        mode.put("mode", "FLAT");
        put(ADMIN, "/api/routes/" + id, mode).expect(409);
        Map<String, Object> dropStation = route(id);
        dropStation.put("stations", List.of(station(1, 1, "Đầu"), station(3, 2, "Cuối")));
        put(ADMIN, "/api/routes/" + id, dropStation).expect(409);
        Map<String, Object> price = route(id);
        price.put("maxFare", 15_000);
        assertEquals(15_000, put(ADMIN, "/api/routes/" + id, price).expect(200).num("maxFare"));
        assertNotNull(find(id));
    }
}
