package com.buscard.backend.spec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import org.junit.jupiter.api.Test;

/**
 * docs/API.md: JSON vào và ra, lỗi dạng {"error":"..."}, ngày yyyy-MM-dd và ngày giờ yyyy-MM-ddTHH:mm:ss,
 * danh sách phân trang {"items":[...],"total":n}. Dữ liệu rác, sai kiểu, đầu vào quá lớn, phân trang cực đoan và chuỗi tìm kiếm
 * trông như injection phải cho lỗi phía client hoặc kết quả đúng, không bao giờ là lỗi server.
 */
class InputValidationSpecTest extends SpecSupport {

    private static final String DATE_TIME = "\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}";
    private static final String DATE = "\\d{4}-\\d{2}-\\d{2}";

    private void expectClientError(Res r, String what) {
        assertTrue(r.status() >= 400 && r.status() < 500, what + " -> " + r.status() + " " + r.raw());
        assertTrue(r.at("error").isTextual(), what + " needs {\"error\":...}: " + r.raw());
    }

    @Test
    void malformedJsonIs400OnEveryWriteEndpoint() {
        SimCard c = activeCard();
        List<String[]> targets = List.of(
                new String[] {"POST", "/api/passengers"}, new String[] {"POST", "/api/cards"},
                new String[] {"POST", "/api/cards/" + c.id + "/lock"}, new String[] {"PUT", "/api/cards/" + c.id + "/sync"},
                new String[] {"POST", "/api/blacklist"}, new String[] {"POST", "/api/issuer/sign"},
                new String[] {"POST", "/api/transactions"}, new String[] {"POST", "/api/routes"},
                new String[] {"POST", "/api/cards/" + c.id + "/reissue"});
        for (String[] t : targets) {
            for (String body : List.of("{", "not json", "[]", "null", "\"text\"", "{\"a\":}", "{}")) {
                Res r = send(token(ADMIN), t[0], t[1], body, null);
                assertEquals(400, r.status(), t[0] + " " + t[1] + " body " + body + " -> " + r.raw());
                assertTrue(r.at("error").isTextual(), r.raw());
            }
        }
    }

    @Test
    void wrongTypesAre400() {
        SimCard c = activeCard();
        Map<String, Object> card = cardBody(new SimCard(newCardId()), "NORMAL", null, today().plusYears(1));
        card.put("cardExpiry", "ngày mai");
        post(ADMIN, "/api/cards", card).expect(400);
        card.put("cardExpiry", today().plusYears(1).toString());
        card.put("category", "VIP");
        post(ADMIN, "/api/cards", card).expect(400);
        card.put("category", "NORMAL");
        card.put("passengerId", "một");
        post(ADMIN, "/api/cards", card).expect(400);

        Map<String, Object> sign = new HashMap<>(Map.of("cardId", c.id, "ins", "abc", "challengeBase64",
                b64(challenge()), "payloadBase64", b64(topUpPayload(10_000, now()))));
        post(KIOSK, "/api/issuer/sign", sign).expect(400);
        sign.put("ins", 1.5);
        Res fractional = post(KIOSK, "/api/issuer/sign", sign);
        expectClientError(fractional, "ins 1.5");

        sync(ADMIN, c.id, "INSTALLED", "NONE").expect(400);
        sync(ADMIN, c.id, "FOO", "NONE").expect(400);
        sync(ADMIN, c.id, "ACTIVE", "MAYBE").expect(400);
        put(ADMIN, "/api/cards/" + c.id + "/sync", Map.of("state", "ACTIVE")).expect(400);

        Map<String, Object> tx = new HashMap<>(Map.of("rawBase64", 12345, "signatureBase64", true));
        expectClientError(post(TERMINAL, "/api/transactions", tx), "numbers for base64");
        Map<String, Object> pass = c.next(TAP_IN, 0, FLAT_ROUTE, 101, now(), 0).body();
        pass.put("passExpiry", "31/12/2026");
        post(TERMINAL, "/api/transactions", pass).expect(400);

        get(ADMIN, "/api/passengers/abc").expect(400);
        get(ADMIN, "/api/transactions?type=FOO").expect(400);
        get(ADMIN, "/api/transactions?from=hôm-nay").expect(400);
        get(ADMIN, "/api/cards?status=SLEEPING").expect(400);
        get(ADMIN, "/api/trips?routeId=x").expect(400);
        put(ADMIN, "/api/routes/abc", Map.of()).expect(400);
        get(TERMINAL, "/api/fares/quote?routeId=" + FLAT_ROUTE + "&category=VIP").expect(400);
        get(TERMINAL, "/api/fares/quote").expect(400);
        get(TERMINAL, "/api/passes/pricing?type=WEEKLY").expect(400);
    }

    @Test
    void requiredFieldsAndLimits() {
        long p = passenger("NORMAL");
        Map<String, Object> body = passengerBody("A".repeat(101), "NORMAL");
        post(ADMIN, "/api/passengers", body).expect(400);
        body = passengerBody("Người Tương Lai", "NORMAL");
        body.put("dateOfBirth", today().plusDays(1).toString());
        post(ADMIN, "/api/passengers", body).expect(400);
        body = passengerBody("Số Sai", "NORMAL");
        body.put("phone", "abc");
        post(ADMIN, "/api/passengers", body).expect(400);
        body = passengerBody("   ", "NORMAL");
        post(ADMIN, "/api/passengers", body).expect(400);
        post(ADMIN, "/api/passengers", passengerBody("Không Đối Tượng", null)).expect(400);

        SimCard c = activeCard();
        post(ADMIN, "/api/cards/" + c.id + "/lock", Map.of("reason", "x".repeat(201))).expect(400);
        post(ADMIN, "/api/cards/" + c.id + "/lock", Map.of("reason", "  ")).expect(400);
        post(ADMIN, "/api/blacklist", Map.of("cardId", c.id, "reason", "")).expect(400);
        assertEquals("ACTIVE", card(c.id).path("status").asText());

        // ảnh: JPEG tối đa 8 KB
        byte[] jpeg = new byte[8 * 1024];
        jpeg[0] = (byte) 0xFF;
        jpeg[1] = (byte) 0xD8;
        jpeg[2] = (byte) 0xFF;
        put(ADMIN, "/api/passengers/" + p + "/photo", Map.of("photoBase64", b64(jpeg))).expect(204);
        asHolderOfPassenger(p, "NORMAL"); // Q2: máy bán vé đọc hành khách trong phiên chủ thẻ của họ
        assertEquals(b64(jpeg), get(KIOSK, "/api/passengers/" + p + "/photo").expect(200).text("photoBase64"));
        assertTrue(get(KIOSK, "/api/passengers/" + p).expect(200).at("hasPhoto").asBoolean());
        byte[] big = Arrays.copyOf(jpeg, 8 * 1024 + 1);
        put(ADMIN, "/api/passengers/" + p + "/photo", Map.of("photoBase64", b64(big))).expect(400);
        byte[] png = {(byte) 0x89, 'P', 'N', 'G', 0, 0};
        put(ADMIN, "/api/passengers/" + p + "/photo", Map.of("photoBase64", b64(png))).expect(400);
        put(ADMIN, "/api/passengers/" + p + "/photo", Map.of("photoBase64", "@@@")).expect(400);
        long other = passenger("NORMAL");
        get(ADMIN, "/api/passengers/" + other + "/photo").expect(404);
        get(ADMIN, "/api/passengers/987654321").expect(404);
    }

    @Test
    void routeValidation() {
        int id = 50_000 + seq();
        Map<String, Object> ok = new HashMap<>(Map.of("routeId", id, "code", "V" + id, "name", "Tuyến hợp lệ",
                "mode", "DISTANCE", "baseFare", 5000, "farePerStation", 1000, "maxFare", 9000,
                "monthlyPassPrice", 100_000, "stations", List.of(Map.of("stationId", 1, "sequenceOrder", 1, "name", "A"),
                        Map.of("stationId", 2, "sequenceOrder", 2, "name", "B"))));
        for (Map.Entry<String, Object> bad : List.<Map.Entry<String, Object>>of(
                Map.entry("routeId", 0), Map.entry("routeId", 65_536), Map.entry("routeId", -1),
                Map.entry("baseFare", -1), Map.entry("maxFare", 4999), Map.entry("mode", "BOAT"),
                Map.entry("code", ""), Map.entry("monthlyPassPrice", 10_000_001),
                Map.entry("stations", List.of(Map.of("stationId", 1, "sequenceOrder", 1, "name", "A"))),
                Map.entry("stations", List.of(Map.of("stationId", 1, "sequenceOrder", 1, "name", "A"),
                        Map.of("stationId", 1, "sequenceOrder", 2, "name", "B"))),
                Map.entry("stations", List.of(Map.of("stationId", 1, "sequenceOrder", 1, "name", "A"),
                        Map.of("stationId", 2, "sequenceOrder", 1, "name", "B"))),
                Map.entry("stations", List.of(Map.of("stationId", 0, "sequenceOrder", 1, "name", "A"),
                        Map.of("stationId", 2, "sequenceOrder", 2, "name", "B"))))) {
            Map<String, Object> body = new HashMap<>(ok);
            body.put(bad.getKey(), bad.getValue());
            post(ADMIN, "/api/routes", body).expect(400);
        }
        post(ADMIN, "/api/routes", ok).expect(200);
        post(ADMIN, "/api/routes", ok).expect(409);
        Map<String, Object> sameCode = new HashMap<>(ok);
        sameCode.put("routeId", id + 1);
        post(ADMIN, "/api/routes", sameCode).expect(409);
        delete(ADMIN, "/api/routes/" + id).expect(204);
        delete(ADMIN, "/api/routes/" + id).expect(404);
    }

    @Test
    void routeWithHistoryOrPassesCannotBeDeletedOrRestructured() {
        int id = 52_000 + seq();
        Map<String, Object> route = new HashMap<>(Map.of("routeId", id, "code", "H" + id, "name", "Tuyến có lịch sử",
                "mode", "FLAT", "baseFare", 6000, "farePerStation", 0, "maxFare", 6000, "monthlyPassPrice", 120_000,
                "stations", List.of(Map.of("stationId", 11, "sequenceOrder", 1, "name", "A"),
                        Map.of("stationId", 12, "sequenceOrder", 2, "name", "B"))));
        post(ADMIN, "/api/routes", route).expect(200);
        SimCard c = activeCard();
        postRec(TERMINAL, c.next(TAP_IN, 0, id, 11, now().minusMinutes(5), 0)).expect(200);
        delete(ADMIN, "/api/routes/" + id).expect(409);
        Map<String, Object> mode = new HashMap<>(route);
        mode.put("mode", "DISTANCE");
        put(ADMIN, "/api/routes/" + id, mode).expect(409);
        Map<String, Object> dropUsed = new HashMap<>(route);
        dropUsed.put("stations", List.of(Map.of("stationId", 12, "sequenceOrder", 1, "name", "B"),
                Map.of("stationId", 13, "sequenceOrder", 2, "name", "C")));
        put(ADMIN, "/api/routes/" + id, dropUsed).expect(409);
        Map<String, Object> fare = new HashMap<>(route);
        fare.put("baseFare", 7000);
        fare.put("maxFare", 7000);
        put(ADMIN, "/api/routes/" + id, fare).expect(200);

        int passRoute = 53_000 + seq();
        Map<String, Object> second = new HashMap<>(route);
        second.put("routeId", passRoute);
        second.put("code", "P" + passRoute);
        post(ADMIN, "/api/routes", second).expect(200);
        SimCard holder = activeCard();
        topUp(holder, 200_000, now().minusHours(2)).expect(200);
        LocalDateTime boughtAt = now().minusHours(1);
        signPass(KIOSK, holder.id, PASS_SINGLE, passRoute, boughtAt.toLocalDate().plusDays(29), 120_000, boughtAt, null)
                .expect(200); // Q2
        postPass(KIOSK, holder.next(BUY_PASS, 120_000, passRoute, 0, boughtAt, PASS_SINGLE), "SINGLE_ROUTE",
                passRoute, boughtAt.toLocalDate().plusDays(29)).expect(200);
        assertEquals(passRoute, card(holder.id).path("passRoute").asInt());
        delete(ADMIN, "/api/routes/" + passRoute).expect(409);
    }

    @Test
    void extremePagingNeverCausesServerErrors() {
        List<String> lists = List.of("/api/passengers", "/api/cards", "/api/transactions", "/api/trips",
                "/api/audit-logs");
        List<String> wrong = new ArrayList<>();
        for (String path : lists) {
            String sep = "?";
            for (String q : List.of("page=-1", "size=0", "size=-5", "page=abc", "size=99999999999",
                    "page=99999999999")) {
                Res r = get(ADMIN, path + sep + q);
                if (r.status() != 400 || !r.at("error").isTextual()) {
                    wrong.add(path + "?" + q + " -> " + r.status() + " " + r.raw());
                }
            }
            Res huge = get(ADMIN, path + "?size=1000000");
            if (huge.status() != 200 || !huge.at("items").isArray() || huge.at("items").size() > 1000) {
                wrong.add(path + "?size=1000000 -> " + huge.status());
            }
            for (String q : List.of("page=2147483647", "page=2147483647&size=500", "page=4294967&size=500",
                    "page=1000000&size=1000000")) {
                Res far = get(ADMIN, path + "?" + q);
                boolean emptyPage = far.status() == 200 && far.at("items").isArray() && far.at("items").isEmpty();
                boolean refused = far.status() == 400 && far.at("error").isTextual();
                if (!emptyPage && !refused) {
                    wrong.add(path + "?" + q + " -> " + far.status() + " " + far.raw());
                }
            }
        }
        assertEquals(List.of(), wrong);
    }

    @Test
    void searchTextIsLiteralNotSqlOrLikePatterns() {
        String marker = "Ngô" + seq();
        long pct = post(ADMIN, "/api/passengers", passengerBody(marker + " 100%_Đúng", "NORMAL")).expect(200).num("id");
        long plain = post(ADMIN, "/api/passengers", passengerBody(marker + " 100XYĐúng", "NORMAL")).expect(200).num("id");
        long quote = post(ADMIN, "/api/passengers", passengerBody(marker + " O'Brien", "NORMAL")).expect(200).num("id");

        assertEquals(Set.of(pct, plain, quote), ids("/api/passengers?q=" + enc(marker)));
        assertEquals(Set.of(pct), ids("/api/passengers?q=" + enc(marker + " 100%_")));
        assertEquals(Set.of(quote), ids("/api/passengers?q=" + enc("O'Brien")));
        assertEquals(Set.of(), ids("/api/passengers?q=" + enc("' OR '1'='1")));
        assertEquals(Set.of(), ids("/api/passengers?q=" + enc("x'; DROP TABLE passengers; --")));
        assertEquals(Set.of(), ids("/api/passengers?q=" + enc(marker + "\\")));
        assertEquals(Set.of(pct, plain, quote), ids("/api/passengers?q=" + enc(marker.toUpperCase())));
        get(ADMIN, "/api/passengers/" + pct).expect(200);
        for (String path : List.of("/api/cards?q=", "/api/audit-logs?q=", "/api/transactions?cardId=",
                "/api/trips?cardId=")) {
            for (String q : List.of("' OR 1=1 --", "%", "_", "\\", "<script>alert(1)</script>", "\u0000", "😀")) {
                Res r = get(ADMIN, path + enc(q));
                if (q.equals("\u0000") && r.status() == 400) {
                    continue; // ký tự điều khiển có thể bị tường lửa yêu cầu từ chối
                }
                assertEquals(200, r.status(), path + q + " -> " + r.raw());
                // một ký tự điều khiển đơn lẻ bị cắt thành chuỗi tìm kiếm rỗng, tức là không lọc gì
                if (!q.equals("😀") && !q.equals("\u0000") && !path.startsWith("/api/audit")) {
                    assertEquals(0, r.num("total"), path + q + " matched something: " + r.raw());
                }
            }
        }
    }

    private Set<Long> ids(String path) {
        Set<Long> out = new TreeSet<>();
        get(ADMIN, path + "&size=500").expect(200).at("items").forEach(i -> out.add(i.path("id").asLong()));
        return out;
    }

    @Test
    void oversizedAndDeeplyNestedBodiesAreRefusedCleanly() {
        String huge = "{\"fullName\":\"" + "A".repeat(25_000_000) + "\",\"dateOfBirth\":\"1990-01-01\","
                + "\"phone\":\"0912345678\",\"category\":\"NORMAL\"}";
        expectClientError(send(token(ADMIN), "POST", "/api/passengers", huge, null), "25 MB name");
        String deep = "{\"a\":".repeat(5_000) + "1" + "}".repeat(5_000);
        expectClientError(send(token(ADMIN), "POST", "/api/passengers", deep, null), "nesting 5000");
        String manyFields = "{" + String.join(",", java.util.Collections.nCopies(50_000, "\"x\":1"))
                + ",\"reason\":\"ok\"}";
        Res r = send(token(ADMIN), "POST", "/api/cards/NOSUCHCARD11/lock", manyFields, null);
        assertTrue(r.status() < 500, r.status() + " " + r.raw());
    }

    @Test
    void protocolErrorsUseTheJsonErrorBody() {
        Res notFound = get(ADMIN, "/api/no-such-endpoint");
        assertEquals(404, notFound.status(), notFound.raw());
        assertTrue(notFound.at("error").isTextual(), notFound.raw());
        Res method = call(ADMIN, "DELETE", "/api/passengers", null);
        assertTrue(method.status() == 405, method.raw());
        assertTrue(method.at("error").isTextual(), method.raw());
        Res media = send(token(ADMIN), "POST", "/api/passengers", "fullName=A", "text/plain");
        assertEquals(415, media.status(), media.raw());
        assertTrue(media.at("error").isTextual(), media.raw());
        for (String path : List.of("/api/cards/%2e%2e%2fadmin", "/api/cards/a%00b", "/api/cards/..;/blacklist",
                "/api/cards/" + "Z".repeat(5_000))) {
            Res r = get(ADMIN, path);
            assertTrue(r.status() == 400 || r.status() == 404, path + " -> " + r.status() + " " + r.raw());
        }
    }

    // ------------------------------------------------------------------ dạng dữ liệu theo hợp đồng

    private static List<String> fields(JsonNode n) {
        List<String> names = new ArrayList<>();
        n.fieldNames().forEachRemaining(names::add);
        return names.stream().sorted().toList();
    }

    private static List<String> sorted(String csv) {
        return Arrays.stream(csv.split(",")).map(String::trim).sorted().toList();
    }

    @Test
    void responsesHaveExactlyTheContractFieldsAndFormats() {
        SimCard c = activeCard("STUDENT");
        topUp(c, 50_000, now().minusMinutes(30)).expect(200);
        JsonNode tx = postRec(TERMINAL, c.next(TAP_IN, 3_500, FLAT_ROUTE, 101, now().minusMinutes(20), 0))
                .expect(200).body();
        JsonNode card = card(c.id);
        assertEquals(sorted("cardId, passengerId, passengerName, publicKeyX509, state, lockReason, adminStatus, status,"
                + " statusReason, category, cardExpiry, balance, passType, passRoute, passExpiry, lastTxCounter,"
                + " blacklisted, replacedBy, replaces, pendingTransfer, transferPass, categoryPendingOnChip, issuedAt,"
                + " updatedAt"), fields(card)); // Q2 thêm categoryPendingOnChip
        assertTrue(card.path("issuedAt").asText().matches(DATE_TIME), card.toString());
        assertTrue(card.path("cardExpiry").asText().matches(DATE), card.toString());

        assertEquals(sorted("id, cardId, txCounter, txType, amount, balanceAfter, routeId, stationId, txTime, flags,"
                + " verified, anomaly, recordedAt"), fields(tx));
        assertTrue(tx.path("txTime").asText().matches(DATE_TIME), "minute-precision card time still has seconds: "
                + tx.path("txTime"));
        assertTrue(tx.path("recordedAt").asText().matches(DATE_TIME), tx.toString());
        assertTrue(tx.path("verified").asBoolean());

        asHolderOf(c); // Q2: máy bán vé đọc hành khách trong phiên chủ thẻ của họ
        JsonNode passenger = get(KIOSK, "/api/passengers/" + c.passengerId).expect(200).body();
        assertEquals(sorted("id, fullName, dateOfBirth, phone, category, hasPhoto, createdAt, updatedAt"),
                fields(passenger));
        assertTrue(passenger.path("dateOfBirth").asText().matches(DATE));

        JsonNode trip = get(ADMIN, "/api/trips?cardId=" + c.id).expect(200).body();
        assertEquals(List.of("items", "total"), fields(trip));
        assertEquals(sorted("id, cardId, routeId, routeCode, boardStation, boardStationName, boardTime, alightStation,"
                + " alightStationName, alightTime, stops, fare, penalty, passUsed, status"), fields(trip.at("/items/0")));
        assertTrue(trip.at("/items/0/boardTime").asText().matches(DATE_TIME), trip.toString());

        post(ADMIN, "/api/blacklist", Map.of("cardId", c.id, "reason", "kiểm thử")).expect(200);
        JsonNode entry = blacklistEntry(c.id);
        assertEquals(sorted("cardId, reason, source, createdBy, createdAt"), fields(entry));
        assertTrue(entry.path("createdAt").asText().matches(DATE_TIME), entry.toString());

        JsonNode route = get(TERMINAL, "/api/routes").expect(200).body().get(0);
        assertEquals(sorted("routeId, code, name, mode, baseFare, farePerStation, maxFare, monthlyPassPrice, stations"),
                fields(route));
        assertEquals(sorted("stationId, sequenceOrder, name"), fields(route.at("/stations/0")));

        assertEquals(sorted("rides, passRides, fareRevenue, penaltyRevenue, passRevenue, topUpTotal, activeCards,"
                + " blacklistedCards, anomalies"), fields(get(ADMIN, "/api/reports/summary").expect(200).body()));
        String day = now().minusMinutes(20).toLocalDate().toString();
        JsonNode ride = get(ADMIN, "/api/reports/ridership?from=" + day + "&to=" + day).expect(200).body().get(0);
        assertEquals(sorted("date, routeId, routeCode, rides, passRides"), fields(ride));
        JsonNode rev = get(ADMIN, "/api/reports/revenue?from=" + day + "&to=" + day).expect(200).body().get(0);
        assertEquals(sorted("date, routeId, routeCode, fareRevenue, penaltyRevenue, passRevenue"), fields(rev));

        JsonNode login = login(TERMINAL, "terminal123").expect(200).body();
        // Tài khoản: thêm họ tên, cờ phải đổi mật khẩu, tuyến của máy quẹt và hành khách của tài khoản hành khách
        assertEquals(sorted("token, username, role, expiresAt, fullName, mustChangePassword, routeId, passengerId"),
                fields(login));
        assertTrue(login.path("expiresAt").asText().matches(DATE_TIME), login.toString());
        assertEquals(List.of("status"), fields(callAs(null, "GET", "/api/health", null).body()));
    }
}
