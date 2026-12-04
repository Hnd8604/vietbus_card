package com.buscard.backend.spec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.slf4j.LoggerFactory;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

/**
 * CLAUDE.md F9 / TASKS B8: mọi thao tác admin và sự kiện bảo mật được ghi nhật ký kèm người thực hiện và có
 * thành công hay không ({@code {id,time,username,role,action,target,detail,success}}). Bí mật (payload PIN, token, mật khẩu,
 * khóa riêng) không bao giờ xuất hiện trong nhật ký, log hay phản hồi API.
 */
@ExtendWith(OutputCaptureExtension.class)
class AuditSecretsSpecTest extends SpecSupport {

    private static final String PIN = "975318";
    private static final byte[] PIN_PAYLOAD = {6, '9', '7', '5', '3', '1', '8'};

    private List<JsonNode> journaled(Runnable action) {
        long before = maxAuditId();
        action.run();
        return auditSince(before);
    }

    private static Predicate<JsonNode> by(String user, String role, boolean success, String mention) {
        return e -> e.path("username").asText().equals(user) && e.path("role").asText().equals(role)
                && e.path("success").asBoolean() == success
                && (e.path("target").asText("").contains(mention) || e.path("detail").asText("").contains(mention));
    }

    private void assertJournaled(String what, String user, String role, boolean success, String mention,
                                 Runnable action) {
        List<JsonNode> entries = journaled(action);
        assertTrue(entries.stream().anyMatch(by(user, role, success, mention)),
                what + ": expected an entry by " + user + " success=" + success + " about " + mention + " in "
                        + entries);
    }

    @Test
    void everyAdminActionOnACardIsJournaledWithTheAdmin() {
        SimCard c = new SimCard(newCardId());
        long p = passenger("NORMAL");
        assertJournaled("register", ADMIN, "ADMIN", true, c.id,
                () -> post(ADMIN, "/api/cards", cardBody(c, "NORMAL", p, today().plusYears(1))).expect(200));
        assertJournaled("sync", ADMIN, "ADMIN", true, c.id, () -> activate(c.id));
        for (String action : List.of("lock", "unlock", "report-lost", "cancel-lost")) {
            assertJournaled(action, ADMIN, "ADMIN", true, c.id, () -> act(c.id, action).expect(200));
        }
        assertJournaled("blacklist add", ADMIN, "ADMIN", true, c.id,
                () -> post(ADMIN, "/api/blacklist", Map.of("cardId", c.id, "reason", "thủ công")).expect(200));
        assertJournaled("blacklist remove", ADMIN, "ADMIN", true, c.id,
                () -> delete(ADMIN, "/api/blacklist/" + c.id).expect(204));
        SimCard fresh = new SimCard(newCardId());
        assertJournaled("reissue", ADMIN, "ADMIN", true, c.id,
                () -> post(ADMIN, "/api/cards/" + c.id + "/reissue", Map.of("newCardId", fresh.id, "publicKeyBase64",
                        fresh.publicKeyBase64(), "cardExpiry", today().plusYears(1).toString(), "reason", "hỏng"))
                        .expect(200));
        assertJournaled("revoke", ADMIN, "ADMIN", true, fresh.id, () -> act(fresh.id, "revoke").expect(200));

        SimCard anon = anonymousCard();
        assertJournaled("link passenger", ADMIN, "ADMIN", true, anon.id,
                () -> put(ADMIN, "/api/cards/" + anon.id + "/passenger", Map.of("passengerId", passenger("NORMAL")))
                        .expect(200));
    }

    @Test
    void refusedAdminActionsAreJournaledAsFailures() {
        SimCard c = activeCard();
        act(c.id, "revoke").expect(200);
        for (String action : List.of("lock", "unlock", "report-lost", "cancel-lost", "revoke")) {
            assertJournaled("refused " + action, ADMIN, "ADMIN", false, c.id, () -> act(c.id, action).expect(409));
        }
        assertJournaled("refused blacklist remove", ADMIN, "ADMIN", false, c.id,
                () -> delete(ADMIN, "/api/blacklist/" + c.id).expect(409));
    }

    @Test
    void passengerAndRouteAdministrationIsJournaled() {
        long[] id = new long[1];
        List<JsonNode> created = journaled(() -> id[0] = post(ADMIN, "/api/passengers",
                passengerBody("Đỗ Nhật Ký", "NORMAL")).expect(200).num("id"));
        assertTrue(created.stream().anyMatch(by(ADMIN, "ADMIN", true, String.valueOf(id[0]))), created.toString());
        asHolderOfPassenger(id[0], "NORMAL"); // Q2: máy bán vé sửa hành khách trong phiên chủ thẻ của họ
        assertJournaled("passenger update by kiosk", KIOSK, "KIOSK", true, String.valueOf(id[0]),
                () -> put(KIOSK, "/api/passengers/" + id[0], passengerBody("Đỗ Nhật Ký Mới", "NORMAL")).expect(200));
        assertJournaled("photo", ADMIN, "ADMIN", true, String.valueOf(id[0]),
                () -> put(ADMIN, "/api/passengers/" + id[0] + "/photo", Map.of("photoBase64",
                        b64(new byte[] {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE0, 0, 0}))).expect(204));
        assertJournaled("refused category change", KIOSK, "KIOSK", false, String.valueOf(id[0]),
                () -> put(KIOSK, "/api/passengers/" + id[0], passengerBody("Đỗ Nhật Ký Mới", "DISABLED")).expect(403));

        int route = 40_000 + seq();
        Map<String, Object> body = new java.util.HashMap<>(Map.of("routeId", route, "code", "A" + route, "name",
                "Tuyến nhật ký", "mode", "FLAT", "baseFare", 5000, "farePerStation", 0, "maxFare", 5000,
                "monthlyPassPrice", 90_000, "stations", List.of(Map.of("stationId", 1, "sequenceOrder", 1, "name", "A"),
                        Map.of("stationId", 2, "sequenceOrder", 2, "name", "B"))));
        assertJournaled("route create", ADMIN, "ADMIN", true, String.valueOf(route),
                () -> post(ADMIN, "/api/routes", body).expect(200));
        body.put("baseFare", 6000);
        body.put("maxFare", 6000);
        assertJournaled("route update", ADMIN, "ADMIN", true, String.valueOf(route),
                () -> put(ADMIN, "/api/routes/" + route, body).expect(200));
        assertJournaled("route delete", ADMIN, "ADMIN", true, String.valueOf(route),
                () -> delete(ADMIN, "/api/routes/" + route).expect(204));
    }

    @Test
    void everyIssuerSignatureAndRefusalIsJournaled() {
        SimCard c = activeCard();
        assertJournaled("kiosk top-up", KIOSK, "KIOSK", true, c.id,
                () -> signTopUp(KIOSK, c.id, 10_000, now()).expect(200));
        assertJournaled("kiosk transfer refused", KIOSK, "KIOSK", false, c.id,
                () -> sign(KIOSK, c.id, INS_TOP_UP, topUpPayload(10_000, now()), "TRANSFER").expect(403));
        assertJournaled("amount refused", KIOSK, "KIOSK", false, c.id,
                () -> signTopUp(KIOSK, c.id, 10, now()).expect(400));
        assertJournaled("terminal refused", TERMINAL, "TERMINAL", false, c.id,
                () -> sign(TERMINAL, c.id, INS_SET_STATUS, new byte[] {CHIP_LOCKED}, null).expect(403));
        assertJournaled("admin unblock", ADMIN, "ADMIN", true, c.id,
                () -> sign(ADMIN, c.id, INS_UNBLOCK_PIN, PIN_PAYLOAD, null).expect(200));
    }

    @Test
    void securityEventsAreJournaled() {
        SimCard c = activeCard();
        SimCard impostor = new SimCard(c.id);
        assertJournaled("bad signature", TERMINAL, "TERMINAL", false, c.id,
                () -> postRec(TERMINAL, impostor.next(TAP_IN, 0, FLAT_ROUTE, 101, now(), 0)).expect(403));
        List<JsonNode> fraud = journaled(() -> postRec(TERMINAL, c.next(TOP_UP, 50_000, 0, 0, now().minusMinutes(2), 0))
                .expect(200));
        assertTrue(fraud.stream().anyMatch(e -> !e.path("success").asBoolean(true)
                && e.toString().contains(c.id)), "unauthorized top-up / fraud journaled: " + fraud);
        assertJournaled("access denied", KIOSK, "KIOSK", false, "/api/reports/summary",
                () -> get(KIOSK, "/api/reports/summary").expect(403));
        List<JsonNode> failed = journaled(() -> login(TERMINAL, "nope").expect(401));
        assertTrue(failed.stream().anyMatch(e -> e.path("username").asText().equals(TERMINAL)
                && !e.path("success").asBoolean(true)), failed.toString());
        login(TERMINAL, "terminal123").expect(200); // đặt lại số lần sai
        String t = freshToken(KIOSK);
        List<JsonNode> logout = journaled(() -> callAs(t, "POST", "/api/auth/logout", null).expect(204));
        assertTrue(logout.stream().anyMatch(e -> e.path("username").asText().equals(KIOSK)
                && e.path("success").asBoolean()), logout.toString());
    }

    @Test
    void auditEntriesHaveTheContractShape() {
        act(activeCard().id, "lock").expect(200);
        JsonNode page = get(ADMIN, "/api/audit-logs?page=0&size=3").expect(200).body();
        assertTrue(page.path("total").asLong() >= 3);
        for (JsonNode e : page.path("items")) {
            List<String> names = new ArrayList<>();
            e.fieldNames().forEachRemaining(names::add);
            assertEquals(List.of("action", "detail", "id", "role", "success", "target", "time", "username"),
                    names.stream().sorted().toList());
            assertTrue(e.path("time").asText().matches("\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}"), e.toString());
        }
    }

    @Test
    void auditSearchFilters() {
        SimCard c = activeCard();
        act(c.id, "lock").expect(200);
        JsonNode byTarget = get(ADMIN, "/api/audit-logs?q=" + c.id).expect(200).body();
        assertTrue(byTarget.path("total").asLong() >= 3, "register, sync, lock: " + byTarget);
        for (JsonNode e : byTarget.path("items")) {
            assertTrue(e.toString().contains(c.id), e.toString());
        }
        String action = byTarget.path("items").get(0).path("action").asText();
        for (JsonNode e : get(ADMIN, "/api/audit-logs?action=" + enc(action) + "&size=50").expect(200).at("items")) {
            assertEquals(action, e.path("action").asText());
        }
        String day = today().toString();
        assertTrue(get(ADMIN, "/api/audit-logs?from=" + day + "&to=" + day).expect(200).num("total") > 0);
        assertEquals(0, get(ADMIN, "/api/audit-logs?from=2000-01-01&to=2000-01-02").expect(200).num("total"));
        assertEquals(0, get(ADMIN, "/api/audit-logs?q=" + enc("' OR '1'='1")).expect(200).num("total"));
        assertEquals(0, get(ADMIN, "/api/audit-logs?q=" + enc("%%%")).expect(200).num("total"));
        get(ADMIN, "/api/audit-logs?from=2025-02-01&to=2025-01-01").expect(400);
    }

    // ------------------------------------------------------------------ bí mật

    @Test
    void secretsNeverReachTheJournalTheLogsOrResponses(CapturedOutput output) {
        LoggerFactory.getLogger(AuditSecretsSpecTest.class).warn("spec-capture-probe");
        SimCard c = activeCard();
        long before = maxAuditId();
        String failedPassword = "Sai-Mat-Khau-Bi-Mat-42";
        login(ADMIN, failedPassword).expect(401);
        Res ok = login(ADMIN, "admin123").expect(200);
        String token = ok.text("token");
        Res signed = sign(ADMIN, c.id, INS_UNBLOCK_PIN, PIN_PAYLOAD, null).expect(200);
        // payload PIN sai định dạng bị từ chối mà không lặp lại nội dung
        byte[] badPin = {9, '9', '7', '5', '3', '1', '8'};
        Res refused = sign(ADMIN, c.id, INS_UNBLOCK_PIN, badPin, null).expect(400);
        Res kioskRefused = sign(KIOSK, c.id, INS_UNBLOCK_PIN, PIN_PAYLOAD, null).expect(403);
        callAs(token, "GET", "/api/cards/" + c.id, null).expect(200);
        callAs(token, "POST", "/api/auth/logout", null).expect(204);

        List<String> secrets = List.of(PIN, b64(PIN_PAYLOAD), b64(badPin), HexFormat.of().formatHex(PIN_PAYLOAD),
                HexFormat.of().withUpperCase().formatHex(PIN_PAYLOAD), token, failedPassword, "admin123", "kiosk123",
                "terminal123");
        List<String> haystacks = new ArrayList<>();
        auditSince(before).forEach(e -> haystacks.add("audit " + e));
        haystacks.add("sign response " + signed.raw());
        haystacks.add("refusal " + refused.raw());
        haystacks.add("kiosk refusal " + kioskRefused.raw());
        haystacks.add("card " + get(ADMIN, "/api/cards/" + c.id).raw());
        haystacks.add("issuer key " + get(ADMIN, "/api/issuer/public-key").raw());
        for (String h : haystacks) {
            for (String s : secrets) {
                assertFalse(h.contains(s), "secret '" + s + "' leaked in " + h);
            }
            assertFalse(h.contains("MIIC"), "something like a PKCS#8 private key in " + h);
        }
        assertTrue(output.getAll().contains("spec-capture-probe"), "log capture works");
        for (String s : secrets) {
            assertFalse(output.getAll().contains(s), "secret '" + s + "' leaked in the logs");
        }
    }

    @Test
    void wholeJournalCarriesNoTokensOrPasswords() {
        List<String> tokens = List.of(freshToken(ADMIN), freshToken(KIOSK), freshToken(TERMINAL), token(ADMIN));
        for (JsonNode e : auditSince(0)) {
            String text = e.toString();
            for (String t : tokens) {
                assertFalse(text.contains(t), "token in journal: " + text);
            }
            for (String p : List.of("admin123", "kiosk123", "terminal123")) {
                assertFalse(text.contains(p), "password in journal: " + text);
            }
        }
    }

    @Test
    void issuerPublicKeyResponseCarriesOnlyThePublicKey() throws Exception {
        JsonNode r = get(KIOSK, "/api/issuer/public-key").expect(200).body();
        List<String> names = new ArrayList<>();
        r.fieldNames().forEachRemaining(names::add);
        assertEquals(List.of("publicKeyBase64"), names);
        java.security.KeyFactory.getInstance("RSA").generatePublic(new java.security.spec.X509EncodedKeySpec(
                java.util.Base64.getDecoder().decode(r.path("publicKeyBase64").asText())));
    }
}
