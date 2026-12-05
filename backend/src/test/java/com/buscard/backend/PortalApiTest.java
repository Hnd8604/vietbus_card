package com.buscard.backend;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.buscard.common.CardConstants.TxType;
import com.fasterxml.jackson.databind.JsonNode;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;

/** Đặc tả 11: tài khoản hành khách liên kết tại quầy bằng thẻ + PIN; cổng hành khách chỉ đọc và tự báo mất. */
class PortalApiTest extends ApiTestSupport {

    private static final AtomicInteger SEQ = new AtomicInteger();
    private static final String PASSWORD = "HanhKhach#1";

    @AfterEach
    void endHolderSession() {
        holderSession = null;
    }

    private static String newUsername() {
        return "hk." + SEQ.incrementAndGet() + "." + System.nanoTime() % 100_000;
    }

    private int newFlatRoute() throws Exception {
        int id = newRouteId();
        post(ADMIN, "/api/routes", Map.of("routeId", id, "code", "P" + id, "name", "Tuyến cổng", "mode", "FLAT",
                "baseFare", 6_000, "farePerStation", 0, "maxFare", 6_000, "monthlyPassPrice", 100_000,
                "stations", List.of(Map.of("stationId", 1, "sequenceOrder", 1, "name", "Bến A"),
                        Map.of("stationId", 2, "sequenceOrder", 2, "name", "Bến B")))).expect(200);
        return id;
    }

    /** Chủ thẻ nhập PIN tại quầy rồi tự chọn tên đăng nhập và mật khẩu; trả về tên đăng nhập. */
    private String openAccount(Card card, long counter) throws Exception {
        asHolderOf(card, counter);
        String username = newUsername();
        post(KIOSK, "/api/cards/" + card.id() + "/portal-account",
                Map.of("username", username, "password", PASSWORD)).expect(200);
        holderSession = null;
        return username;
    }

    private String portalToken(String username) throws Exception {
        return login(username, PASSWORD).expect(200).text("token");
    }

    private Reply portal(String token, HttpMethod method, String path, Object body) throws Exception {
        return callWithToken(token, method, path, body);
    }

    @Test
    void anAccountIsOpenedOnlyWithTheCardHoldersPinProof() throws Exception {
        Card card = activeCard();
        String path = "/api/cards/" + card.id() + "/portal-account";
        Map<String, Object> body = Map.of("username", newUsername(), "password", PASSWORD);
        post(KIOSK, path, body).expect(403);
        post(ADMIN, path, body).expect(403); // kể cả Admin: phải có thẻ và PIN
        get(KIOSK, path).expect(403);
        post(TERMINAL, path, body).expect(403);

        asHolderOf(card, 0);
        get(KIOSK, path).expect(404);
        post(KIOSK, path, Map.of("username", newUsername(), "password", "ngan")).expect(400);
        Reply created = post(KIOSK, path, body).expect(200);
        assertEquals(body.get("username"), created.text("username"));
        assertTrue(created.at("enabled").asBoolean());
        assertEquals(body.get("username"), get(KIOSK, path).expect(200).text("username"));
        post(KIOSK, path, Map.of("username", newUsername(), "password", PASSWORD)).expect(409);
        assertNotNull(audit("PORTAL_ACCOUNT_CREATE", card.id()));

        Reply login = login((String) body.get("username"), PASSWORD).expect(200);
        assertEquals("PASSENGER", login.text("role"));
        assertEquals(card.passengerId(), login.num("passengerId"));
        assertFalse(login.at("mustChangePassword").asBoolean());

        // tên đăng nhập đã dùng không được cấp lại cho hành khách khác
        holderSession = null;
        Card other = activeCard();
        asHolderOf(other, 0);
        post(KIOSK, "/api/cards/" + other.id() + "/portal-account", body).expect(409);
        // phiên chủ thẻ của thẻ này không dùng được cho thẻ khác
        post(KIOSK, path, Map.of("username", newUsername(), "password", PASSWORD)).expect(403);
    }

    @Test
    void thePassengerSeesTheirCardsHistoryAndTripsOnly() throws Exception {
        int route = newFlatRoute();
        Card card = activeCard();
        topUp(card, 1, 50_000, 50_000).expect(200);
        tx(card, 2, TxType.TAP_IN, 6_000, 44_000, route, 1, RECENT.plusMinutes(10), 0).expect(200);
        String token = portalToken(openAccount(card, 2));

        JsonNode me = portal(token, HttpMethod.GET, "/api/portal/me", null).expect(200).body();
        assertEquals(card.passengerId(), me.path("passengerId").asLong());
        assertEquals("Nguyễn Văn A", me.path("fullName").asText());
        JsonNode c = me.path("cards").get(0);
        assertEquals(card.id(), c.path("cardId").asText());
        assertEquals("ACTIVE", c.path("status").asText());
        assertEquals(44_000, c.path("balance").asLong());
        assertFalse(c.path("lowBalance").asBoolean());
        assertEquals(RECENT.plusMinutes(10).toString().substring(0, 16), c.path("balanceAsOf").asText().substring(0, 16));
        assertTrue(c.path("canReportLost").asBoolean());
        assertTrue(c.path("publicKeyX509").isMissingNode() && c.path("lastTxCounter").isMissingNode());

        JsonNode txs = portal(token, HttpMethod.GET, "/api/portal/cards/" + card.id() + "/transactions", null)
                .expect(200).body();
        assertEquals(2, txs.path("total").asLong());
        JsonNode tap = txs.path("items").get(0);
        assertEquals("TAP_IN", tap.path("txType").asText());
        assertEquals("P" + route, tap.path("routeCode").asText());
        assertEquals("Bến A", tap.path("stationName").asText());
        assertTrue(tap.path("anomaly").isMissingNode(), "đối soát nội bộ không lộ ra cổng hành khách");

        JsonNode trips = portal(token, HttpMethod.GET, "/api/portal/trips", null).expect(200).body();
        assertEquals(1, trips.path("total").asLong());
        assertEquals(card.id(), trips.path("items").get(0).path("cardId").asText());
        assertEquals(1, portal(token, HttpMethod.GET, "/api/portal/trips?cardId=" + card.id(), null)
                .expect(200).num("total"));

        Card stranger = activeCard();
        portal(token, HttpMethod.GET, "/api/portal/cards/" + stranger.id() + "/transactions", null).expect(404);
        portal(token, HttpMethod.GET, "/api/portal/cards/NOSUCHCARD/transactions", null).expect(404);
        portal(token, HttpMethod.GET, "/api/portal/trips?cardId=" + stranger.id(), null).expect(404);
        portal(token, HttpMethod.POST, "/api/portal/cards/" + stranger.id() + "/report-lost",
                Map.of("password", PASSWORD)).expect(404);
    }

    @Test
    void passengerAccountsCannotReachStaffApisAndStaffCannotReachThePortal() throws Exception {
        Card card = activeCard();
        String token = portalToken(openAccount(card, 0));
        String id = card.id();
        String[][] staffOnly = {
                {"GET", "/api/cards/" + id}, {"GET", "/api/cards/" + id + "/challenge"}, {"GET", "/api/cards"},
                {"POST", "/api/cards/" + id + "/holder-session"}, {"POST", "/api/cards/" + id + "/fraud-report"},
                {"POST", "/api/cards/" + id + "/report-lost"}, {"GET", "/api/cards/" + id + "/portal-account"},
                {"GET", "/api/blacklist"}, {"POST", "/api/issuer/sign"}, {"GET", "/api/issuer/public-key"},
                {"POST", "/api/transactions"}, {"GET", "/api/transactions/card/" + id}, {"GET", "/api/trips"},
                {"GET", "/api/routes"}, {"GET", "/api/fares/quote"}, {"GET", "/api/passes/pricing"},
                {"GET", "/api/passengers/" + card.passengerId()}, {"GET", "/api/users"}, {"GET", "/api/audit-logs"},
                {"GET", "/api/reports/summary"},
        };
        for (String[] e : staffOnly) {
            HttpMethod m = HttpMethod.valueOf(e[0]);
            int status = portal(token, m, e[1], m == HttpMethod.POST ? "{}" : null).status();
            assertEquals(403, status, e[0] + " " + e[1]);
        }
        portal(token, HttpMethod.GET, "/api/auth/me", null).expect(200);
        for (String user : new String[] {ADMIN, KIOSK, TERMINAL}) {
            get(user, "/api/portal/me").expect(403);
            get(user, "/api/portal/trips").expect(403);
        }
        get(null, "/api/portal/me").expect(401);
    }

    @Test
    void thePassengerReportsALostCardWithTheirPassword() throws Exception {
        Card card = activeCard();
        String username = openAccount(card, 0);
        String token = portalToken(username);
        String path = "/api/portal/cards/" + card.id() + "/report-lost";

        portal(token, HttpMethod.POST, path, Map.of("password", "sai-mat-khau")).expect(400);
        assertEquals("ACTIVE", card(card.id()).text("status"));
        assertNull(blacklistEntry(card.id()));
        JsonNode refused = audit("PORTAL_REPORT_LOST", card.id());
        assertNotNull(refused);
        assertFalse(refused.path("success").asBoolean());

        Reply lost = portal(token, HttpMethod.POST, path, Map.of("password", PASSWORD, "reason", "Rơi trên xe"))
                .expect(200);
        assertEquals("LOST", lost.text("status"));
        assertFalse(lost.at("canReportLost").asBoolean());
        assertEquals("LOST", card(card.id()).text("status"));
        assertNotNull(blacklistEntry(card.id()));
        JsonNode entry = audit("CARD_REPORT_LOST", card.id());
        assertEquals(username, entry.path("username").asText());
        assertEquals("PASSENGER", entry.path("role").asText());
        assertTrue(entry.path("detail").asText().contains("Rơi trên xe"));
        portal(token, HttpMethod.POST, path, Map.of("password", PASSWORD)).expect(409);
        // hủy báo mất phải ra quầy
        portal(token, HttpMethod.POST, "/api/cards/" + card.id() + "/cancel-lost", Map.of("reason", "x")).expect(403);
        // thẻ đã báo mất không dùng để mở hay đặt lại tài khoản được
        asHolderOf(card, 0);
        post(KIOSK, "/api/cards/" + card.id() + "/portal-account/reset-password",
                Map.of("password", "MatKhauMoi#1")).expect(409);
    }

    @Test
    void aForgottenPasswordIsResetAtTheKioskWithTheCardNotByTheAdmin() throws Exception {
        Card card = activeCard();
        String username = openAccount(card, 0);
        String token = portalToken(username);
        String reset = "/api/cards/" + card.id() + "/portal-account/reset-password";

        post(KIOSK, reset, Map.of("password", "MatKhauMoi#1")).expect(403);
        post(ADMIN, "/api/users/" + username + "/reset-password", Map.of("password", "MatKhauMoi#1")).expect(400);

        asHolderOf(card, 0);
        post(KIOSK, reset, Map.of("password", "MatKhauMoi#1")).expect(200);
        holderSession = null;
        portal(token, HttpMethod.GET, "/api/portal/me", null).expect(401);
        login(username, PASSWORD).expect(401);
        Reply fresh = login(username, "MatKhauMoi#1").expect(200);
        assertFalse(fresh.at("mustChangePassword").asBoolean());
        assertNotNull(audit("PORTAL_PASSWORD_RESET", card.id()));

        // hành khách tự đổi mật khẩu như mọi tài khoản
        portal(fresh.text("token"), HttpMethod.POST, "/api/auth/change-password",
                Map.of("oldPassword", "MatKhauMoi#1", "newPassword", PASSWORD)).expect(204);
        login(username, PASSWORD).expect(200);
    }

    @Test
    void theAdminCanDisableAPassengerAccountButNotTurnItIntoStaff() throws Exception {
        Card card = activeCard();
        String username = openAccount(card, 0);
        String token = portalToken(username);
        JsonNode listed = get(ADMIN, "/api/users?role=PASSENGER&q=" + username).expect(200).at("items").get(0);
        assertEquals(card.passengerId(), listed.path("passengerId").asLong());

        Map<String, Object> toStaff = new java.util.HashMap<>(Map.of("fullName", "Nguyễn Văn A", "role", "KIOSK",
                "enabled", true));
        put(ADMIN, "/api/users/" + username, toStaff).expect(400);
        Map<String, Object> off = new java.util.HashMap<>(Map.of("fullName", "Nguyễn Văn A", "role", "PASSENGER",
                "enabled", false));
        put(ADMIN, "/api/users/" + username, off).expect(200);
        portal(token, HttpMethod.GET, "/api/portal/me", null).expect(401);
        login(username, PASSWORD).expect(401);
    }
}
