package com.buscard.backend.spec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import java.nio.ByteBuffer;
import java.security.PublicKey;
import java.security.Signature;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * docs/API.md: every API except "Công khai" needs a bearer token; missing/invalid token is 401, wrong role 403.
 * Every endpoint is tried as anonymous, with a garbage, an expired and a logged-out token, and as each role.
 */
class RoleMatrixSpecTest extends SpecSupport {

    private static final Set<String> ALL = Set.of(ADMIN, KIOSK, TERMINAL);
    private static final Set<String> ADMIN_KIOSK = Set.of(ADMIN, KIOSK);
    private static final Set<String> ADMIN_ONLY = Set.of(ADMIN);
    private static final String MISSING = "NOSUCHCARD01";

    private record Endpoint(String method, String path, Supplier<Object> body, Set<String> allowed) {
        @Override
        public String toString() {
            return method + " " + path;
        }
    }

    private static final Map<Integer, Map<String, Object>> FIXTURES = new HashMap<>();
    private SimCard card;
    private long passengerId;
    private String passengerName;

    @BeforeEach
    void fixture() {
        Map<String, Object> f = FIXTURES.computeIfAbsent(port, p -> {
            Map<String, Object> m = new HashMap<>();
            long pid = post(ADMIN, "/api/passengers", passengerBody("Lê Văn Bảo Mật", "STUDENT")).expect(200).num("id");
            SimCard c = new SimCard(newCardId());
            post(ADMIN, "/api/cards", cardBody(c, "STUDENT", pid, today().plusYears(1))).expect(200);
            activate(c.id);
            m.put("card", c);
            m.put("pid", pid);
            m.put("name", "Lê Văn Bảo Mật");
            return m;
        });
        card = (SimCard) f.get("card");
        passengerId = (long) f.get("pid");
        passengerName = (String) f.get("name");
    }

    private List<Endpoint> endpoints() {
        String c = card.id;
        long p = passengerId;
        Map<String, Object> reason = Map.of("reason", "kiểm thử quyền");
        List<Endpoint> e = new ArrayList<>();
        e.add(new Endpoint("POST", "/api/passengers", () -> passengerBody("Người Mới " + seq(), "NORMAL"), ADMIN_ONLY));
        // Q2: kiosks lost the lists and need a holder session (none here) for one passenger or card history
        e.add(new Endpoint("GET", "/api/passengers?q=&page=0&size=5", null, ADMIN_ONLY));
        e.add(new Endpoint("GET", "/api/passengers/" + p, null, ADMIN_ONLY));
        e.add(new Endpoint("PUT", "/api/passengers/" + p, () -> passengerBody(passengerName, "STUDENT"), ADMIN_ONLY));
        e.add(new Endpoint("PUT", "/api/passengers/" + p + "/photo",
                () -> Map.of("photoBase64", b64(new byte[] {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE0, 1, 2})),
                ADMIN_ONLY));
        e.add(new Endpoint("GET", "/api/passengers/" + p + "/photo", null, ADMIN_ONLY));
        e.add(new Endpoint("POST", "/api/cards", () -> {
            SimCard fresh = new SimCard(newCardId());
            return cardBody(fresh, "NORMAL", null, today().plusYears(1));
        }, ADMIN_ONLY));
        e.add(new Endpoint("GET", "/api/cards?q=&page=0&size=5", null, ADMIN_ONLY));
        e.add(new Endpoint("GET", "/api/cards/" + c + "/challenge", null, ALL));
        e.add(new Endpoint("POST", "/api/cards/" + c + "/holder-session", () -> Map.of("challengeBase64",
                b64(challenge()), "signatureBase64", b64(new byte[128]), "txCounter", 0), ADMIN_KIOSK));
        e.add(new Endpoint("POST", "/api/cards/" + MISSING + "/fraud-report", () -> Map.of("challengeBase64",
                b64(challenge()), "signatureBase64", b64(new byte[128]), "txCounter", 0, "reason", "x"), ALL));
        e.add(new Endpoint("GET", "/api/cards/" + c, null, ALL));
        for (String action : List.of("lock", "unlock", "report-lost", "cancel-lost", "revoke")) {
            e.add(new Endpoint("POST", "/api/cards/" + MISSING + "/" + action, () -> reason, ADMIN_ONLY));
        }
        e.add(new Endpoint("POST", "/api/cards/" + MISSING + "/reissue", () -> Map.of("newCardId", newCardId(),
                "publicKeyBase64", new SimCard("X").publicKeyBase64(), "cardExpiry", today().plusYears(1).toString(),
                "reason", "kiểm thử"), ADMIN_ONLY));
        e.add(new Endpoint("PUT", "/api/cards/" + MISSING + "/passenger", () -> Map.of("passengerId", p), ADMIN_ONLY));
        e.add(new Endpoint("PUT", "/api/cards/" + c + "/sync", () -> Map.of("state", "ACTIVE", "lockReason", "NONE"),
                ADMIN_KIOSK));
        e.add(new Endpoint("GET", "/api/blacklist", null, ALL));
        e.add(new Endpoint("POST", "/api/blacklist", () -> Map.of("cardId", MISSING, "reason", "x"), ADMIN_ONLY));
        e.add(new Endpoint("DELETE", "/api/blacklist/" + MISSING, null, ADMIN_ONLY));
        e.add(new Endpoint("GET", "/api/issuer/public-key", null, ADMIN_KIOSK));
        // per-command rules: TERMINAL may never sign TOP_UP
        e.add(new Endpoint("POST", "/api/issuer/sign", () -> Map.of("cardId", MISSING, "ins", INS_TOP_UP,
                "challengeBase64", b64(challenge()), "payloadBase64", b64(topUpPayload(10_000, now()))), ADMIN_KIOSK));
        e.add(new Endpoint("POST", "/api/transactions", () -> Map.of("rawBase64", b64(new byte[40]),
                "signatureBase64", b64(new byte[128])), ALL));
        e.add(new Endpoint("GET", "/api/transactions?page=0&size=5", null, ADMIN_ONLY));
        e.add(new Endpoint("GET", "/api/transactions/card/" + c, null, ADMIN_ONLY));
        e.add(new Endpoint("GET", "/api/trips?page=0&size=5", null, ADMIN_ONLY));
        e.add(new Endpoint("GET", "/api/trips?cardId=" + c, null, ADMIN_ONLY));
        e.add(new Endpoint("GET", "/api/reports/ridership", null, ADMIN_ONLY));
        e.add(new Endpoint("GET", "/api/reports/revenue", null, ADMIN_ONLY));
        e.add(new Endpoint("GET", "/api/reports/summary", null, ADMIN_ONLY));
        e.add(new Endpoint("GET", "/api/audit-logs?page=0&size=5", null, ADMIN_ONLY));
        e.add(new Endpoint("GET", "/api/routes", null, ALL));
        e.add(new Endpoint("GET", "/api/fares/quote?routeId=" + FLAT_ROUTE, null, ALL));
        e.add(new Endpoint("GET", "/api/passes/pricing?type=INTERLINE", null, ALL));
        e.add(new Endpoint("POST", "/api/routes", this::newRouteBody, ADMIN_ONLY));
        e.add(new Endpoint("PUT", "/api/routes/65000", this::newRouteBody, ADMIN_ONLY));
        e.add(new Endpoint("DELETE", "/api/routes/65001", null, ADMIN_ONLY));
        return e;
    }

    private Map<String, Object> newRouteBody() {
        int id = 30_000 + seq();
        Map<String, Object> m = new HashMap<>();
        m.put("routeId", id);
        m.put("code", "R" + id);
        m.put("name", "Tuyến kiểm thử " + id);
        m.put("mode", "FLAT");
        m.put("baseFare", 6000);
        m.put("farePerStation", 0);
        m.put("maxFare", 6000);
        m.put("monthlyPassPrice", 100_000);
        m.put("stations", List.of(Map.of("stationId", 1, "sequenceOrder", 1, "name", "A"),
                Map.of("stationId", 2, "sequenceOrder", 2, "name", "B")));
        return m;
    }

    private Res hit(String token, Endpoint e) {
        return callAs(token, e.method, e.path, e.body == null ? null : e.body.get());
    }

    @Test
    void publicEndpointsNeedNoToken() {
        assertEquals("UP", callAs(null, "GET", "/api/health", null).expect(200).text("status"));
        // a broken token must not make a public endpoint fail
        callAs("garbage", "GET", "/api/health", null).expect(200);
        login(ADMIN, "wrong-password").expect(401);
    }

    @Test
    void everyProtectedEndpointRefusesMissingAndGarbageTokensWith401() {
        List<String> wrong = new ArrayList<>();
        for (Endpoint e : endpoints()) {
            for (String token : new String[] {null, "garbage-token", "", token(ADMIN) + "x"}) {
                Res r = hit(token, e);
                if (r.status() != 401 || !r.at("error").isTextual()) {
                    wrong.add(e + " token=" + token + " -> " + r.status() + " " + r.raw());
                }
            }
        }
        assertEquals(List.of(), wrong);
    }

    @Test
    void eachRoleGetsExactly403OnlyWhereTheContractDeniesIt() {
        List<String> wrong = new ArrayList<>();
        for (Endpoint e : endpoints()) {
            for (String role : ALL) {
                Res r = hit(token(role), e);
                boolean allowed = e.allowed.contains(role);
                if (allowed && (r.status() == 401 || r.status() == 403 || r.status() >= 500)) {
                    wrong.add(role + " should pass " + e + " but got " + r.status() + " " + r.raw());
                } else if (!allowed && (r.status() != 403 || !r.at("error").isTextual())) {
                    wrong.add(role + " should get 403 on " + e + " but got " + r.status() + " " + r.raw());
                }
            }
        }
        assertEquals(List.of(), wrong);
    }

    @Test
    void expiredTokensAreRefusedEverywhere() {
        String admin = freshToken(ADMIN);
        String terminal = freshToken(TERMINAL);
        get(ADMIN, "/api/cards/" + card.id).expect(200);
        clock.advance(Duration.ofHours(12).plusMinutes(1));
        List<String> wrong = new ArrayList<>();
        for (Endpoint e : endpoints()) {
            for (String token : List.of(admin, terminal)) {
                Res r = hit(token, e);
                if (r.status() != 401) {
                    wrong.add(e + " -> " + r.status());
                }
            }
        }
        assertEquals(List.of(), wrong);
    }

    @Test
    void loggedOutTokensAreRefusedEverywhereButOtherSessionsSurvive() {
        for (String role : ALL) {
            String first = freshToken(role);
            String second = freshToken(role);
            callAs(first, "POST", "/api/auth/logout", null).expect(204);
            List<String> wrong = new ArrayList<>();
            for (Endpoint e : endpoints()) {
                Res r = hit(first, e);
                if (r.status() != 401) {
                    wrong.add(role + " " + e + " -> " + r.status());
                }
            }
            assertEquals(List.of(), wrong);
            callAs(first, "POST", "/api/auth/logout", null).expect(401);
            callAs(second, "GET", "/api/cards/" + card.id, null).expect(200);
        }
        callAs(null, "POST", "/api/auth/logout", null).expect(401);
    }

    @Test
    void terminalNeverReceivesPassengerData() {
        Res r = get(TERMINAL, "/api/cards/" + card.id).expect(200);
        assertTrue(r.at("passengerId").isNull() || r.at("passengerId").isMissingNode(), r.raw());
        assertTrue(r.at("passengerName").isNull() || r.at("passengerName").isMissingNode(), r.raw());
        assertFalse(r.raw().contains(passengerName), r.raw());
        // the category is needed for the discount and stays visible
        assertEquals("STUDENT", r.text("category"));

        // the same card as ADMIN does carry the owner
        Res admin = get(ADMIN, "/api/cards/" + card.id).expect(200);
        assertEquals(passengerId, admin.num("passengerId"));
        assertEquals(passengerName, admin.text("passengerName"));

        for (String path : List.of("/api/passengers", "/api/passengers/" + passengerId, "/api/cards?q=" + enc("Bảo Mật"),
                "/api/transactions/card/" + card.id, "/api/trips?cardId=" + card.id, "/api/audit-logs?q=" + card.id)) {
            Res denied = get(TERMINAL, path).expect(403);
            assertFalse(denied.raw().contains(passengerName), path);
        }
        for (Res other : List.of(get(TERMINAL, "/api/blacklist"),
                postRec(TERMINAL, card.signedRec(999_999, TAP_IN, 0, 0, FLAT_ROUTE, 101, now(), 0)))) {
            assertFalse(other.raw().contains(passengerName), other.raw());
            assertFalse(other.raw().contains("passengerName"), other.raw());
        }
    }

    @Test
    void deniedRequestsChangeNothingAndAreJournaledWithTheCaller() {
        SimCard c = activeCard();
        long before = maxAuditId();
        post(KIOSK, "/api/cards/" + c.id + "/revoke", Map.of("reason", "x")).expect(403);
        post(TERMINAL, "/api/cards/" + c.id + "/report-lost", Map.of("reason", "x")).expect(403);
        post(TERMINAL, "/api/blacklist", Map.of("cardId", c.id, "reason", "x")).expect(403);
        sync(TERMINAL, c.id, "LOCKED", "ADMIN").expect(403);
        JsonNode now = card(c.id);
        assertEquals("ACTIVE", now.path("status").asText());
        assertEquals("NORMAL", now.path("adminStatus").asText());
        assertEquals("ACTIVE", now.path("state").asText());
        assertNull(blacklistEntry(c.id));

        SimCard ghost = new SimCard(newCardId());
        post(KIOSK, "/api/cards", cardBody(ghost, "NORMAL", null, today().plusYears(1))).expect(403);
        get(ADMIN, "/api/cards/" + ghost.id).expect(404);

        post(ADMIN, "/api/blacklist", Map.of("cardId", c.id, "reason", "thủ công")).expect(200);
        delete(KIOSK, "/api/blacklist/" + c.id).expect(403);
        assertNotNull(blacklistEntry(c.id));

        List<JsonNode> denied = auditSince(before).stream().filter(a -> !a.path("success").asBoolean(true)).toList();
        assertTrue(denied.stream().anyMatch(a -> a.path("username").asText().equals(KIOSK)
                && a.toString().contains(c.id)), "kiosk denial journaled: " + denied);
        assertTrue(denied.stream().anyMatch(a -> a.path("username").asText().equals(TERMINAL)
                && a.toString().contains(c.id)), "terminal denial journaled: " + denied);
    }

    /** Q2: with the holder session of the fixture card, the kiosk passes where the matrix denies it. */
    @Test
    void kioskWithTheHolderSessionReachesThatPassengerAndCardOnly() {
        // a card of its own: other tests post made-up counters for the shared fixture card
        SimCard own = activeCard("STUDENT");
        asHolderOf(own);
        get(KIOSK, "/api/passengers/" + own.passengerId).expect(200);
        put(KIOSK, "/api/passengers/" + own.passengerId, passengerBody(passengerName, "STUDENT")).expect(200);
        get(KIOSK, "/api/transactions/card/" + own.id).expect(200);
        get(KIOSK, "/api/trips?cardId=" + own.id).expect(200);
        assertEquals(passengerName, get(KIOSK, "/api/cards/" + own.id).expect(200).text("passengerName"));
        get(KIOSK, "/api/passengers/" + passengerId).expect(403);
        get(KIOSK, "/api/passengers?q=&page=0&size=5").expect(403);
        get(KIOSK, "/api/cards?q=&page=0&size=5").expect(403);
        get(KIOSK, "/api/passengers/" + passenger("NORMAL")).expect(403);
        get(TERMINAL, "/api/passengers/" + passengerId).expect(403);
    }

    @Test
    void kioskEditsPassengersButCannotChangeTheCategory() {
        long p = passenger("NORMAL");
        asHolderOfPassenger(p, "NORMAL"); // Q2
        Map<String, Object> body = passengerBody("Đã Đổi Tên", "NORMAL");
        assertEquals("Đã Đổi Tên", put(KIOSK, "/api/passengers/" + p, body).expect(200).text("fullName"));
        body.put("category", "ELDERLY");
        put(KIOSK, "/api/passengers/" + p, body).expect(403);
        assertEquals("NORMAL", get(ADMIN, "/api/passengers/" + p).expect(200).text("category"));
        assertEquals("ELDERLY", put(ADMIN, "/api/passengers/" + p, body).expect(200).text("category"));
    }

    @Test
    void kioskSeesTripsOfOneCardOnly() {
        // Q2: only with the holder session of that card (a card of its own, whose counter is real)
        SimCard own = activeCard();
        get(KIOSK, "/api/trips?cardId=" + own.id).expect(403);
        asHolderOf(own);
        get(KIOSK, "/api/trips?cardId=" + own.id).expect(200);
        get(KIOSK, "/api/trips").expect(403);
        get(KIOSK, "/api/trips?cardId=").expect(403);
        get(KIOSK, "/api/trips?cardId=%20%20").expect(403);
    }

    // ------------------------------------------------------------------ issuer per-command rules

    private static byte[] status(int chipState) {
        return new byte[] {(byte) chipState};
    }

    private static byte[] unblockPin() {
        return new byte[] {6, '9', '7', '5', '3', '1', '8'};
    }

    @Test
    void kioskMaySignOnlyOrdinaryTopUps() {
        SimCard c = activeCard();
        signTopUp(KIOSK, c.id, 20_000, now()).expect(200);
        sign(KIOSK, c.id, INS_TOP_UP, topUpPayload(20_000, now()), "TRANSFER").expect(403);
        sign(KIOSK, c.id, INS_SET_STATUS, status(CHIP_LOCKED), null).expect(403);
        sign(KIOSK, c.id, INS_SET_STATUS, status(CHIP_ACTIVE), null).expect(403);
        sign(KIOSK, c.id, INS_UNBLOCK_PIN, unblockPin(), null).expect(403);
        sign(KIOSK, c.id, INS_ACTIVATE, new byte[0], null).expect(403);
        sign(KIOSK, c.id, INS_UPDATE_PARAMS, new byte[5], null).expect(403);
    }

    @Test
    void terminalMayOnlyLockABlacklistedCard() {
        SimCard c = activeCard();
        sign(TERMINAL, c.id, INS_SET_STATUS, status(CHIP_LOCKED), null).expect(403);
        signTopUp(TERMINAL, c.id, 20_000, now()).expect(403);
        post(ADMIN, "/api/blacklist", Map.of("cardId", c.id, "reason", "gian lận")).expect(200);
        sign(TERMINAL, c.id, INS_SET_STATUS, status(CHIP_LOCKED), null).expect(200);
        sign(TERMINAL, c.id, INS_SET_STATUS, status(CHIP_ACTIVE), null).expect(403);
        sign(TERMINAL, c.id, INS_SET_STATUS, status(CHIP_REVOKED), null).expect(403);
        signTopUp(TERMINAL, c.id, 20_000, now()).expect(403);
        sign(TERMINAL, c.id, INS_UNBLOCK_PIN, unblockPin(), null).expect(403);
        sign(TERMINAL, c.id, INS_ACTIVATE, new byte[0], null).expect(403);
    }

    @Test
    void adminSignsEveryIssuerCommandAndRevokedCardsOnlyGetDisabled() {
        SimCard c = activeCard();
        sign(ADMIN, c.id, INS_SET_STATUS, status(CHIP_ACTIVE), null).expect(200);
        sign(ADMIN, c.id, INS_SET_STATUS, status(CHIP_LOCKED), null).expect(200);
        sign(ADMIN, c.id, INS_UNBLOCK_PIN, unblockPin(), null).expect(200);
        sign(ADMIN, c.id, INS_ACTIVATE, new byte[0], null).expect(200);
        sign(ADMIN, c.id, INS_UPDATE_PARAMS, new byte[5], null).expect(200);
        signTopUp(ADMIN, c.id, 20_000, now()).expect(200);

        act(c.id, "revoke").expect(200);
        sign(ADMIN, c.id, INS_SET_STATUS, status(CHIP_LOCKED), null).expect(200);
        sign(ADMIN, c.id, INS_SET_STATUS, status(CHIP_REVOKED), null).expect(200);
        sign(ADMIN, c.id, INS_SET_STATUS, status(CHIP_ACTIVE), null).expect(409);
        sign(ADMIN, c.id, INS_UNBLOCK_PIN, unblockPin(), null).expect(409);
        sign(ADMIN, c.id, INS_ACTIVATE, new byte[0], null).expect(409);
        signTopUp(ADMIN, c.id, 20_000, now()).expect(409);
    }

    @Test
    void issuerSignatureCoversChallengeCardAndCommand() throws Exception {
        SimCard c = activeCard();
        String keyB64 = get(KIOSK, "/api/issuer/public-key").expect(200).text("publicKeyBase64");
        PublicKey issuer = java.security.KeyFactory.getInstance("RSA")
                .generatePublic(new java.security.spec.X509EncodedKeySpec(Base64.getDecoder().decode(keyB64)));
        byte[] ch = challenge();
        byte[] payload = topUpPayload(50_000, now());
        byte[] sig = Base64.getDecoder().decode(
                sign(KIOSK, c.id, INS_TOP_UP, ch, payload, null).expect(200).text("signatureBase64"));

        byte[] id = new byte[16];
        byte[] ascii = c.id.getBytes(java.nio.charset.StandardCharsets.US_ASCII);
        System.arraycopy(ascii, 0, id, 0, ascii.length);
        assertTrue(verify(issuer, sig, ch, id, new byte[] {(byte) INS_TOP_UP}, payload));
        byte[] otherChallenge = ch.clone();
        otherChallenge[0] ^= 1;
        assertFalse(verify(issuer, sig, otherChallenge, id, new byte[] {(byte) INS_TOP_UP}, payload));
        byte[] otherAmount = ByteBuffer.wrap(payload.clone()).putInt(0, 500_000).array();
        assertFalse(verify(issuer, sig, ch, id, new byte[] {(byte) INS_TOP_UP}, otherAmount));
    }

    private static boolean verify(PublicKey key, byte[] sig, byte[]... parts) throws Exception {
        Signature s = Signature.getInstance("SHA256withRSA");
        s.initVerify(key);
        for (byte[] p : parts) {
            s.update(p);
        }
        return s.verify(sig);
    }
}
