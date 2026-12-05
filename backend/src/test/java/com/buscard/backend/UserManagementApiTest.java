package com.buscard.backend;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.buscard.backend.domain.Role;
import com.buscard.backend.domain.UserEntity;
import com.buscard.backend.repo.UserRepository;
import com.buscard.backend.service.ApiException;
import com.buscard.backend.service.UserService;
import com.buscard.common.CardConstants.TxType;
import com.fasterxml.jackson.databind.JsonNode;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpMethod;

/** Đặc tả 1 (mở rộng): Admin quản lý tài khoản nhân viên; mọi tài khoản tự đổi mật khẩu. */
class UserManagementApiTest extends ApiTestSupport {

    private static final AtomicInteger SEQ = new AtomicInteger();
    private static final String TEMP = "TamThoi#2026";
    private static final String OWN = "CuaToi#2026";

    @Autowired
    private UserService userService;

    @Autowired
    private UserRepository users;

    private static String newUsername(String prefix) {
        return prefix + "." + SEQ.incrementAndGet() + "." + System.nanoTime() % 100_000;
    }

    private Map<String, Object> userBody(String username, String role, String password, Integer routeId) {
        Map<String, Object> m = new HashMap<>();
        m.put("username", username);
        m.put("fullName", "Nhân viên " + username);
        m.put("role", role);
        m.put("password", password);
        m.put("routeId", routeId);
        return m;
    }

    private Map<String, Object> updateBody(String fullName, String role, boolean enabled, Integer routeId) {
        Map<String, Object> m = new HashMap<>();
        m.put("fullName", fullName);
        m.put("role", role);
        m.put("enabled", enabled);
        m.put("routeId", routeId);
        return m;
    }

    /** Tạo tài khoản, đổi mật khẩu lần đầu, trả về token dùng được. */
    private String readyAccount(String username, String role, Integer routeId) throws Exception {
        post(ADMIN, "/api/users", userBody(username, role, TEMP, routeId)).expect(200);
        String token = login(username, TEMP).expect(200).text("token");
        callWithToken(token, HttpMethod.POST, "/api/auth/change-password",
                Map.of("oldPassword", TEMP, "newPassword", OWN)).expect(204);
        return token;
    }

    private int newRoute() throws Exception {
        int id = newRouteId();
        post(ADMIN, "/api/routes", Map.of("routeId", id, "code", "U" + id, "name", "Tuyến tài khoản", "mode", "FLAT",
                "baseFare", 7_000, "farePerStation", 0, "maxFare", 7_000, "monthlyPassPrice", 100_000,
                "stations", List.of(Map.of("stationId", 1, "sequenceOrder", 1, "name", "A"),
                        Map.of("stationId", 2, "sequenceOrder", 2, "name", "B")))).expect(200);
        return id;
    }

    @Test
    void newStaffMustChangeThePasswordTheAdminSetBeforeUsingAnyOtherApi() throws Exception {
        String name = newUsername("quay");
        Reply created = post(ADMIN, "/api/users", userBody(name, "KIOSK", TEMP, null)).expect(200);
        assertEquals("KIOSK", created.text("role"));
        assertTrue(created.at("mustChangePassword").asBoolean());
        assertTrue(created.at("enabled").asBoolean());
        assertTrue(created.at("passwordHash").isMissingNode() && created.at("password").isMissingNode(),
                created.body().toString());

        Reply login = login(name, TEMP).expect(200);
        assertTrue(login.at("mustChangePassword").asBoolean());
        assertEquals("Nhân viên " + name, login.text("fullName"));
        String token = login.text("token");

        Reply blocked = callWithToken(token, HttpMethod.GET, "/api/routes", null).expect(403);
        assertTrue(blocked.text("error").contains("đổi mật khẩu"), blocked.body().toString());
        assertTrue(callWithToken(token, HttpMethod.GET, "/api/auth/me", null).expect(200)
                .at("mustChangePassword").asBoolean());

        callWithToken(token, HttpMethod.POST, "/api/auth/change-password",
                Map.of("oldPassword", "sai-mat-khau", "newPassword", OWN)).expect(400);
        callWithToken(token, HttpMethod.POST, "/api/auth/change-password",
                Map.of("oldPassword", TEMP, "newPassword", TEMP)).expect(400);
        callWithToken(token, HttpMethod.POST, "/api/auth/change-password",
                Map.of("oldPassword", TEMP, "newPassword", "ngan")).expect(400);
        callWithToken(token, HttpMethod.POST, "/api/auth/change-password",
                Map.of("oldPassword", TEMP, "newPassword", name.toUpperCase())).expect(400);
        callWithToken(token, HttpMethod.POST, "/api/auth/change-password",
                Map.of("oldPassword", TEMP, "newPassword", OWN)).expect(204);

        callWithToken(token, HttpMethod.GET, "/api/routes", null).expect(200);
        assertFalse(callWithToken(token, HttpMethod.GET, "/api/auth/me", null).expect(200)
                .at("mustChangePassword").asBoolean());
        login(name, TEMP).expect(401);
        assertFalse(login(name, OWN).expect(200).at("mustChangePassword").asBoolean());

        JsonNode create = audit("USER_CREATE", name);
        assertNotNull(create);
        assertEquals("admin", create.path("username").asText());
        assertNotNull(audit("PASSWORD_CHANGE", name));
        for (JsonNode e : get(ADMIN, "/api/audit-logs?q=" + name + "&size=100").expect(200).at("items")) {
            assertFalse(e.toString().contains(TEMP) || e.toString().contains(OWN), "password leaked: " + e);
        }
    }

    @Test
    void changingThePasswordKeepsThisSessionAndEndsTheOthers() throws Exception {
        String name = newUsername("doi");
        String first = readyAccount(name, "TERMINAL", null);
        String second = login(name, OWN).expect(200).text("token");
        callWithToken(second, HttpMethod.POST, "/api/auth/change-password",
                Map.of("oldPassword", OWN, "newPassword", "MoiHon#2027")).expect(204);
        callWithToken(second, HttpMethod.GET, "/api/routes", null).expect(200);
        callWithToken(first, HttpMethod.GET, "/api/routes", null).expect(401);
    }

    @Test
    void onlyAdminsManageAccounts() throws Exception {
        for (String user : new String[] {KIOSK, TERMINAL}) {
            get(user, "/api/users").expect(403);
            get(user, "/api/users/admin").expect(403);
            post(user, "/api/users", userBody(newUsername("x"), "ADMIN", TEMP, null)).expect(403);
            put(user, "/api/users/admin", updateBody("x", "KIOSK", true, null)).expect(403);
            post(user, "/api/users/admin/reset-password", Map.of("password", TEMP)).expect(403);
        }
        get(null, "/api/users").expect(401);
        JsonNode admin = get(ADMIN, "/api/users?role=ADMIN").expect(200).at("items");
        assertTrue(admin.findValuesAsText("username").contains("admin"), admin.toString());
        get(ADMIN, "/api/users/nobody-here").expect(404);
    }

    @Test
    void usernamesAndPasswordsAreValidated() throws Exception {
        post(ADMIN, "/api/users", userBody("ab", "KIOSK", TEMP, null)).expect(400);
        post(ADMIN, "/api/users", userBody("có dấu", "KIOSK", TEMP, null)).expect(400);
        post(ADMIN, "/api/users", userBody(newUsername("ngan"), "KIOSK", "1234567", null)).expect(400);
        String same = newUsername("trung");
        post(ADMIN, "/api/users", userBody(same, "KIOSK", same, null)).expect(400);
        post(ADMIN, "/api/users", userBody(newUsername("hk"), "PASSENGER", TEMP, null)).expect(400);
        post(ADMIN, "/api/users", userBody(newUsername("tuyen"), "KIOSK", TEMP, newRoute())).expect(400);
        post(ADMIN, "/api/users", userBody(newUsername("tuyen"), "TERMINAL", TEMP, 64_999)).expect(400);

        String mixed = "Le.Van." + SEQ.incrementAndGet();
        assertEquals(mixed.toLowerCase(), post(ADMIN, "/api/users", userBody(mixed, "KIOSK", TEMP, null))
                .expect(200).text("username"));
        post(ADMIN, "/api/users", userBody(mixed.toLowerCase(), "TERMINAL", TEMP, null)).expect(409);
        post(ADMIN, "/api/users", userBody("admin", "KIOSK", TEMP, null)).expect(409);
    }

    @Test
    void disablingAnAccountEndsItsSessionsAndBlocksLogin() throws Exception {
        String name = newUsername("khoa");
        String token = readyAccount(name, "TERMINAL", null);
        callWithToken(token, HttpMethod.GET, "/api/blacklist", null).expect(200);

        Reply off = put(ADMIN, "/api/users/" + name, updateBody("Đã nghỉ", "TERMINAL", false, null)).expect(200);
        assertFalse(off.at("enabled").asBoolean());
        callWithToken(token, HttpMethod.GET, "/api/blacklist", null).expect(401);
        Reply refused = login(name, OWN).expect(401);
        assertTrue(refused.text("error").contains("vô hiệu hóa"), refused.body().toString());
        assertNotNull(audit("LOGIN_DISABLED", name));
        assertTrue(audit("USER_UPDATE", name).path("detail").asText().contains("vô hiệu hóa"));

        put(ADMIN, "/api/users/" + name, updateBody("Đi làm lại", "TERMINAL", true, null)).expect(200);
        login(name, OWN).expect(200);
        assertTrue(get(ADMIN, "/api/users?enabled=true&q=" + name).expect(200).num("total") == 1);
    }

    @Test
    void changingTheRoleEndsSessionsAndTakesEffect() throws Exception {
        String name = newUsername("vaitro");
        String token = readyAccount(name, "KIOSK", null);
        callWithToken(token, HttpMethod.GET, "/api/issuer/public-key", null).expect(200);
        put(ADMIN, "/api/users/" + name, updateBody("Lái xe", "TERMINAL", true, null)).expect(200);
        callWithToken(token, HttpMethod.GET, "/api/issuer/public-key", null).expect(401);
        String fresh = login(name, OWN).expect(200).text("token");
        callWithToken(fresh, HttpMethod.GET, "/api/issuer/public-key", null).expect(403);

        put(ADMIN, "/api/users/" + name, updateBody("Lái xe", "PASSENGER", true, null)).expect(400);
    }

    @Test
    void anAdminCannotDemoteLockOrResetThemself() throws Exception {
        put(ADMIN, "/api/users/admin", updateBody("Quản trị", "KIOSK", true, null)).expect(409);
        put(ADMIN, "/api/users/admin", updateBody("Quản trị", "ADMIN", false, null)).expect(409);
        post(ADMIN, "/api/users/admin/reset-password", Map.of("password", TEMP)).expect(400);
        assertEquals("Quản trị viên", put(ADMIN, "/api/users/admin",
                updateBody("Quản trị viên", "ADMIN", true, null)).expect(200).text("fullName"));
        login("admin", "admin123").expect(200);
    }

    /** Qua API, Admin luôn tự là một Admin khác người bị sửa; lệnh song song (ở đây: tác vụ hệ thống) vẫn bị chặn. */
    @Test
    void theLastActiveAdminIsNeverDisabledOrDemoted() {
        for (UserEntity u : users.findAll()) {
            if (u.getRole() == Role.ADMIN && u.isEnabled() && !u.getUsername().equals("admin")) {
                userService.update(u.getUsername(), u.getFullName(), Role.ADMIN, false, null);
            }
        }
        ApiException disabled = assertThrows(ApiException.class,
                () -> userService.update("admin", "Quản trị", Role.ADMIN, false, null));
        assertTrue(disabled.getMessage().contains("ít nhất một"));
        assertThrows(ApiException.class, () -> userService.update("admin", "Quản trị", Role.KIOSK, true, null));
        assertTrue(users.findById("admin").orElseThrow().isEnabled());
    }

    @Test
    void resetPasswordForcesAChangeAndEndsSessions() throws Exception {
        String name = newUsername("quen");
        String token = readyAccount(name, "KIOSK", null);
        Reply reset = post(ADMIN, "/api/users/" + name + "/reset-password", Map.of("password", "DatLai#2026"))
                .expect(200);
        assertTrue(reset.at("mustChangePassword").asBoolean());
        callWithToken(token, HttpMethod.GET, "/api/routes", null).expect(401);
        login(name, OWN).expect(401);
        assertTrue(login(name, "DatLai#2026").expect(200).at("mustChangePassword").asBoolean());
        post(ADMIN, "/api/users/" + name + "/reset-password", Map.of("password", "123")).expect(400);
        assertNotNull(audit("PASSWORD_RESET", name));
    }

    @Test
    void aTerminalBoundToARouteIsWarnedAboutOtherRoutesAndTheRouteCannotBeDeleted() throws Exception {
        int bound = newRoute();
        int other = newRoute();
        String name = newUsername("xe");
        String token = readyAccount(name, "TERMINAL", bound);
        assertEquals(bound, login(name, OWN).expect(200).at("routeId").asInt());
        delete(ADMIN, "/api/routes/" + bound).expect(409);

        Card card = activeCard();
        // bản ghi có chữ ký thẻ vẫn được nhận, chỉ ghi cảnh báo
        callWithToken(token, HttpMethod.POST, "/api/transactions",
                signed(card, raw(card, 1, TxType.TAP_IN, 0, 0, other, 1, RECENT, 0))).expect(200);
        JsonNode warning = audit("TERMINAL_ROUTE_MISMATCH", card.id());
        assertNotNull(warning);
        assertEquals(name, warning.path("username").asText());

        Card onRoute = activeCard();
        callWithToken(token, HttpMethod.POST, "/api/transactions",
                signed(onRoute, raw(onRoute, 1, TxType.TAP_IN, 0, 0, bound, 1, RECENT, 0))).expect(200);
        assertNull(audit("TERMINAL_ROUTE_MISMATCH", onRoute.id()));

        put(ADMIN, "/api/users/" + name, updateBody("Lái xe", "TERMINAL", true, null)).expect(200);
        callWithToken(token, HttpMethod.GET, "/api/routes", null).expect(401);
        delete(ADMIN, "/api/routes/" + bound).expect(409); // đã có giao dịch
        int unused = newRoute();
        String spare = newUsername("xe");
        readyAccount(spare, "TERMINAL", unused);
        delete(ADMIN, "/api/routes/" + unused).expect(409);
        put(ADMIN, "/api/users/" + spare, updateBody("Lái xe", "TERMINAL", true, null)).expect(200);
        delete(ADMIN, "/api/routes/" + unused).expect(204);
    }
}
