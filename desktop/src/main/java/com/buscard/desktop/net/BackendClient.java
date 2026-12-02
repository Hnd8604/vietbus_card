package com.buscard.desktop.net;

import com.buscard.common.CardConstants.Category;
import com.buscard.common.CardConstants.PassType;
import com.buscard.common.CardIds;
import com.buscard.common.CardInfo;
import com.buscard.common.IssuerAuthority;
import com.buscard.common.RsaKeys;
import com.buscard.desktop.net.Api.AuditLog;
import com.buscard.desktop.net.Api.BlacklistEntry;
import com.buscard.desktop.net.Api.Card;
import com.buscard.desktop.net.Api.Login;
import com.buscard.desktop.net.Api.Page;
import com.buscard.desktop.net.Api.PassQuote;
import com.buscard.desktop.net.Api.Passenger;
import com.buscard.desktop.net.Api.Revenue;
import com.buscard.desktop.net.Api.Ridership;
import com.buscard.desktop.net.Api.Route;
import com.buscard.desktop.net.Api.Summary;
import com.buscard.desktop.net.Api.Trip;
import com.buscard.desktop.net.Api.Tx;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JavaType;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.interfaces.RSAPublicKey;
import java.time.Duration;
import java.time.LocalDate;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.stream.Collectors;

/**
 * Typed client of the REST contract in {@code docs/API.md}. Every call blocks: never use it on the EDT.
 *
 * <p>Failures are {@link AuthRequiredException} (log in again), {@link BackendRejectedException} (refused) or
 * {@link BackendUnavailableException} (try again later).
 */
public class BackendClient {

    /** Signature purpose of the top-up that moves the old balance onto a reissued card. */
    public static final String PURPOSE_TRANSFER = "TRANSFER";

    private static final Duration TIMEOUT = Duration.ofSeconds(5);
    /** Upper bound of one call, body included. */
    private static final Duration DEADLINE = Duration.ofSeconds(6);

    private final HttpClient http = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1)
            .connectTimeout(Duration.ofSeconds(2)).build();
    private final ObjectMapper json = newMapper();

    private volatile String baseUrl;
    private volatile Login session;
    private volatile Runnable onAuthRequired = () -> { };
    /** Cardholder session (PIN proven by the card) a KIOSK needs to read that card's personal data. */
    private volatile HolderSession holder;

    private record HolderSession(String cardId, String token) {
    }

    public BackendClient(String baseUrl) {
        setBaseUrl(baseUrl);
    }

    public static ObjectMapper newMapper() {
        return new ObjectMapper().registerModule(new JavaTimeModule())
                .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS)
                .enable(DeserializationFeature.READ_UNKNOWN_ENUM_VALUES_AS_NULL)
                .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES);
    }

    public String getBaseUrl() {
        return baseUrl;
    }

    public final void setBaseUrl(String url) {
        String normalized = url == null || url.isBlank() ? "http://localhost:8080" : url.trim().replaceAll("/+$", "");
        try {
            String scheme = URI.create(normalized).getScheme();
            if (!"http".equals(scheme) && !"https".equals(scheme)) {
                throw new IllegalArgumentException();
            }
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("Địa chỉ Backend không hợp lệ: " + normalized);
        }
        this.baseUrl = normalized;
    }

    /** Called (on the calling thread) when the backend answers 401 to an authenticated request. */
    public void setOnAuthRequired(Runnable callback) {
        this.onAuthRequired = callback;
    }

    // ------------------------------------------------------------------ auth

    public Login getSession() {
        return session;
    }

    public boolean isLoggedIn() {
        return session != null;
    }

    public Login login(String username, String password) {
        try {
            Login login = parse(send("POST", "/api/auth/login", Map.of("username", username, "password", password),
                    false), type(Login.class));
            session = login;
            holder = null;
            return login;
        } catch (AuthRequiredException e) {
            throw new BackendRejectedException(401, "Sai tên đăng nhập hoặc mật khẩu");
        } catch (RateLimitedException e) {
            throw new BackendRejectedException(429, "Tài khoản tạm khóa do đăng nhập sai nhiều lần, "
                    + "vui lòng thử lại sau 5 phút");
        }
    }

    public void logout() {
        if (session == null) {
            return;
        }
        try {
            send("POST", "/api/auth/logout", Map.of(), true);
        } catch (BackendException ignored) {
            // The local token is dropped below whatever the backend answered.
        } finally {
            session = null;
            holder = null;
        }
    }

    public boolean isOnline() {
        try {
            send("GET", "/api/health", null, false);
            return true;
        } catch (BackendRejectedException | RateLimitedException e) {
            return true;
        } catch (BackendException e) {
            return false;
        }
    }

    // ------------------------------------------------------------------ cardholder session & fraud reports

    /** One-use 16-byte challenge from the backend, valid 2 minutes. */
    public byte[] cardChallenge(String cardId) {
        JsonNode n = parse(send("GET", "/api/cards/" + enc(cardId) + "/challenge", null, true), type(JsonNode.class));
        return Base64.getDecoder().decode(n.path("challengeBase64").asText());
    }

    /** Opens a cardholder session from an INTERNAL_AUTH P1=01 signature; {@code txCounter} as GET_INFO reported it. */
    public void openHolderSession(String cardId, byte[] challenge, byte[] signature, long txCounter) {
        JsonNode n = parse(send("POST", "/api/cards/" + enc(cardId) + "/holder-session", Map.of("challengeBase64",
                b64(challenge), "signatureBase64", b64(signature), "txCounter", txCounter), true),
                type(JsonNode.class));
        holder = new HolderSession(cardId, n.path("token").asText());
    }

    public boolean hasHolderSession(String cardId) {
        HolderSession h = holder;
        return h != null && h.cardId().equals(cardId);
    }

    /** Called when the card leaves the slot, another card arrives, or the operator changes. */
    public void clearHolderSession() {
        holder = null;
    }

    /** Proves with an INTERNAL_AUTH P1=00 signature that the card's counter is behind the backend. */
    public Card fraudReport(String cardId, byte[] challenge, byte[] signature, long txCounter, String reason) {
        return parse(send("POST", "/api/cards/" + enc(cardId) + "/fraud-report", Map.of("challengeBase64",
                b64(challenge), "signatureBase64", b64(signature), "txCounter", txCounter, "reason", reason), true),
                type(Card.class));
    }

    // ------------------------------------------------------------------ issuer

    public RSAPublicKey issuerPublicKey() {
        JsonNode n = parse(send("GET", "/api/issuer/public-key", null, true), type(JsonNode.class));
        return (RSAPublicKey) RsaKeys.fromBase64(n.path("publicKeyBase64").asText());
    }

    /** Backend-signed issuer commands; {@code purpose} may be null. */
    public IssuerAuthority issuer(String purpose) {
        return (challenge, cardId, ins, payload) -> {
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("cardId", CardIds.toText(cardId));
            body.put("ins", ins);
            body.put("challengeBase64", b64(challenge));
            body.put("payloadBase64", payload == null ? "" : b64(payload));
            if (purpose != null) {
                body.put("purpose", purpose);
            }
            JsonNode n = parse(send("POST", "/api/issuer/sign", body, true), type(JsonNode.class));
            return Base64.getDecoder().decode(n.path("signatureBase64").asText());
        };
    }

    public IssuerAuthority issuer() {
        return issuer(null);
    }

    // ------------------------------------------------------------------ passengers

    public Passenger createPassenger(String fullName, LocalDate dob, String phone, Category category) {
        return parse(send("POST", "/api/passengers", passengerBody(fullName, dob, phone, category), true),
                type(Passenger.class));
    }

    public Passenger updatePassenger(long id, String fullName, LocalDate dob, String phone, Category category) {
        return parse(send("PUT", "/api/passengers/" + id, passengerBody(fullName, dob, phone, category), true),
                type(Passenger.class));
    }

    private static Map<String, Object> passengerBody(String fullName, LocalDate dob, String phone, Category cat) {
        return Map.of("fullName", fullName, "dateOfBirth", dob.toString(), "phone", phone, "category", cat.name());
    }

    public Page<Passenger> passengers(String q, int page, int size) {
        return page("/api/passengers", Passenger.class, params("q", q, "page", page, "size", size));
    }

    public Passenger passenger(long id) {
        return parse(send("GET", "/api/passengers/" + id, null, true), type(Passenger.class));
    }

    public void putPhoto(long passengerId, byte[] jpeg) {
        send("PUT", "/api/passengers/" + passengerId + "/photo", Map.of("photoBase64", b64(jpeg)), true);
    }

    /** The stored photo, or null when the passenger has none. */
    public byte[] photo(long passengerId) {
        try {
            JsonNode n = parse(send("GET", "/api/passengers/" + passengerId + "/photo", null, true),
                    type(JsonNode.class));
            String value = n.path("photoBase64").asText("");
            return value.isEmpty() || "null".equals(value) ? null : Base64.getDecoder().decode(value);
        } catch (BackendRejectedException e) {
            if (e.status() == 404) {
                return null;
            }
            throw e;
        }
    }

    // ------------------------------------------------------------------ cards

    public Card registerCard(String cardId, String publicKeyBase64, Category category, LocalDate expiry,
                             long passengerId) {
        return parse(send("POST", "/api/cards", Map.of("cardId", cardId, "publicKeyBase64", publicKeyBase64,
                "category", category.name(), "cardExpiry", expiry.toString(), "passengerId", passengerId), true),
                type(Card.class));
    }

    public Page<Card> cards(String q, String status, int page, int size) {
        return page("/api/cards", Card.class, params("q", q, "status", status, "page", page, "size", size));
    }

    /** The registered card, or null if the backend does not know it. */
    public Card card(String cardId) {
        try {
            return parse(send("GET", "/api/cards/" + enc(cardId), null, true), type(Card.class));
        } catch (BackendRejectedException e) {
            if (e.status() == 404) {
                return null;
            }
            throw e;
        }
    }

    /** {@code action}: lock, unlock, report-lost, cancel-lost or revoke. */
    public Card cardAction(String cardId, String action, String reason) {
        return parse(send("POST", "/api/cards/" + enc(cardId) + "/" + action, Map.of("reason", reason), true),
                type(Card.class));
    }

    public Card reissue(String oldCardId, String newCardId, String publicKeyBase64, LocalDate expiry, String reason) {
        return parse(send("POST", "/api/cards/" + enc(oldCardId) + "/reissue", Map.of("newCardId", newCardId,
                "publicKeyBase64", publicKeyBase64, "cardExpiry", expiry.toString(), "reason", reason), true),
                type(Card.class));
    }

    /** Only for a card without passenger; categories must match. */
    public Card linkPassenger(String cardId, long passengerId) {
        return parse(send("PUT", "/api/cards/" + enc(cardId) + "/passenger", Map.of("passengerId", passengerId), true),
                type(Card.class));
    }

    /** Reports chip state. Balance, counter and pass are never sent: they only follow signed transactions. */
    public Card syncCard(CardInfo info) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("state", info.state().name());
        body.put("lockReason", info.lockReason().name());
        body.put("category", info.category().name());
        body.put("cardExpiry", info.cardExpiry().toString());
        return parse(send("PUT", "/api/cards/" + enc(info.cardId()) + "/sync", body, true), type(Card.class));
    }

    // ------------------------------------------------------------------ blacklist

    public List<BlacklistEntry> blacklist() {
        return list("/api/blacklist", BlacklistEntry.class, "");
    }

    public BlacklistEntry addToBlacklist(String cardId, String reason) {
        return parse(send("POST", "/api/blacklist", Map.of("cardId", cardId, "reason", reason), true),
                type(BlacklistEntry.class));
    }

    public void removeFromBlacklist(String cardId) {
        send("DELETE", "/api/blacklist/" + enc(cardId), null, true);
    }

    // ------------------------------------------------------------------ transactions

    /** Returns only if the backend confirmed it stored exactly this record. */
    public void postTransaction(String cardId, long counter, String rawBase64, String signatureBase64,
                                PassType passType, Integer passRoute, LocalDate passExpiry) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("rawBase64", rawBase64);
        body.put("signatureBase64", signatureBase64);
        if (passType != null) {
            body.put("passType", passType.name());
        }
        if (passRoute != null) {
            body.put("passRoute", passRoute);
        }
        if (passExpiry != null) {
            body.put("passExpiry", passExpiry.toString());
        }
        Tx stored = parse(send("POST", "/api/transactions", body, true), type(Tx.class));
        if (stored == null || !cardId.equals(stored.cardId()) || stored.txCounter() != counter) {
            throw new BackendUnavailableException("Backend không xác nhận đúng giao dịch vừa gửi", null);
        }
    }

    public Page<Tx> transactions(String cardId, String txType, LocalDate from, LocalDate to, boolean anomaliesOnly,
                                 int page, int size) {
        return page("/api/transactions", Tx.class, params("cardId", cardId, "type", txType, "from", from, "to", to,
                "anomaly", anomaliesOnly ? "true" : null, "page", page, "size", size));
    }

    public List<Tx> cardTransactions(String cardId) {
        return list("/api/transactions/card/" + enc(cardId), Tx.class, "");
    }

    // ------------------------------------------------------------------ trips, reports, audit

    public Page<Trip> trips(String cardId, Integer routeId, LocalDate from, LocalDate to, int page, int size) {
        return page("/api/trips", Trip.class, params("cardId", cardId, "routeId", routeId, "from", from, "to", to,
                "page", page, "size", size));
    }

    public List<Ridership> ridership(LocalDate from, LocalDate to, Integer routeId) {
        return list("/api/reports/ridership", Ridership.class, params("from", from, "to", to, "routeId", routeId));
    }

    public List<Revenue> revenue(LocalDate from, LocalDate to, Integer routeId) {
        return list("/api/reports/revenue", Revenue.class, params("from", from, "to", to, "routeId", routeId));
    }

    public Summary summary(LocalDate from, LocalDate to) {
        return parse(send("GET", "/api/reports/summary" + params("from", from, "to", to), null, true),
                type(Summary.class));
    }

    public Page<AuditLog> auditLogs(String q, String action, LocalDate from, LocalDate to, int page, int size) {
        return page("/api/audit-logs", AuditLog.class,
                params("q", q, "action", action, "from", from, "to", to, "page", page, "size", size));
    }

    // ------------------------------------------------------------------ routes & prices

    public List<Route> routes() {
        return list("/api/routes", Route.class, "");
    }

    public Route createRoute(Route route) {
        return parse(send("POST", "/api/routes", route, true), type(Route.class));
    }

    public Route updateRoute(Route route) {
        return parse(send("PUT", "/api/routes/" + route.routeId(), route, true), type(Route.class));
    }

    public void deleteRoute(int routeId) {
        send("DELETE", "/api/routes/" + routeId, null, true);
    }

    public PassQuote passQuote(PassType passType, int routeId, Category category) {
        return parse(send("GET", "/api/passes/pricing" + params("type", passType,
                "routeId", passType == PassType.SINGLE_ROUTE ? routeId : null, "category", category), null, true),
                type(PassQuote.class));
    }

    // ------------------------------------------------------------------ plumbing

    private JavaType type(Class<?> c) {
        return json.constructType(c);
    }

    private <T> List<T> list(String path, Class<T> item, String query) {
        return parse(send("GET", path + query, null, true),
                json.getTypeFactory().constructCollectionType(List.class, item));
    }

    private <T> Page<T> page(String path, Class<T> item, String query) {
        Page<T> page = parse(send("GET", path + query, null, true),
                json.getTypeFactory().constructParametricType(Page.class, item));
        return page.items() == null ? new Page<>(List.of(), page.total()) : page;
    }

    private <T> T parse(String body, JavaType type) {
        try {
            return json.readValue(body, type);
        } catch (JsonProcessingException | IllegalArgumentException e) {
            throw new BackendUnavailableException("Backend trả về dữ liệu không đọc được", e);
        }
    }

    private String send(String method, String path, Object body, boolean authenticated) {
        Login current = session;
        if (authenticated && current == null) {
            throw new AuthRequiredException("Chưa đăng nhập Backend");
        }
        HttpResponse<String> resp;
        try {
            HttpRequest.Builder req = HttpRequest.newBuilder(URI.create(baseUrl + path)).timeout(TIMEOUT);
            if (authenticated) {
                req.header("Authorization", "Bearer " + current.token());
                HolderSession h = holder;
                if (h != null && needsHolder(path, h.cardId())) {
                    req.header("X-Card-Session", h.token());
                }
            }
            if (body == null) {
                req.method(method, HttpRequest.BodyPublishers.noBody());
            } else {
                req.header("Content-Type", "application/json")
                        .method(method, HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body)));
            }
            // The request timeout does not cover a body that stalls after the headers: bound the whole exchange.
            CompletableFuture<HttpResponse<String>> pending =
                    http.sendAsync(req.build(), HttpResponse.BodyHandlers.ofString());
            try {
                resp = pending.get(DEADLINE.toMillis(), TimeUnit.MILLISECONDS);
            } finally {
                pending.cancel(true);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new BackendUnavailableException("Yêu cầu tới Backend bị ngắt", e);
        } catch (TimeoutException e) {
            throw new BackendUnavailableException("Backend không trả lời kịp (" + baseUrl + ")", e);
        } catch (ExecutionException e) {
            throw new BackendUnavailableException("Không kết nối được Backend (" + baseUrl + ")", e.getCause());
        } catch (IOException e) {
            throw new BackendUnavailableException("Không gửi được yêu cầu tới Backend (" + baseUrl + ")", e);
        }
        int status = resp.statusCode();
        if (status >= 200 && status < 300) {
            return resp.body();
        }
        String error = errorText(resp.body());
        if (status == 401) {
            if (authenticated && session == current) {
                session = null;
                onAuthRequired.run();
            }
            throw new AuthRequiredException("Phiên đăng nhập đã hết hạn, vui lòng đăng nhập lại");
        }
        if (status == 429) {
            throw new RateLimitedException("Backend đang từ chối tạm thời: " + error);
        }
        // A redirect or the like does not come from our backend: nothing was decided about the request.
        if (status < 400 || status >= 500 || status == 408) {
            throw new ServerErrorException("Backend tạm thời lỗi (HTTP " + status + "): " + error);
        }
        throw new BackendRejectedException(status, status == 403 && error.isBlank()
                ? "Tài khoản không có quyền thực hiện thao tác này" : error + " (HTTP " + status + ")");
    }

    /** The calls on one card's personal data that a KIOSK may only make within a cardholder session. */
    private static boolean needsHolder(String path, String cardId) {
        return path.startsWith("/api/passengers/") || path.startsWith("/api/transactions/card/")
                || path.startsWith("/api/trips?") || path.equals("/api/cards/" + enc(cardId));
    }

    private String errorText(String body) {
        try {
            JsonNode error = json.readTree(body).path("error");
            return error.isMissingNode() ? body : error.asText();
        } catch (Exception e) {
            return body == null ? "" : body;
        }
    }

    private static String params(Object... kv) {
        Map<String, Object> map = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) {
            if (kv[i + 1] != null && !kv[i + 1].toString().isBlank()) {
                map.put((String) kv[i], kv[i + 1]);
            }
        }
        return map.isEmpty() ? "" : map.entrySet().stream()
                .map(e -> e.getKey() + "=" + enc(e.getValue().toString())).collect(Collectors.joining("&", "?", ""));
    }

    private static String enc(String s) {
        return URLEncoder.encode(s, StandardCharsets.UTF_8).replace("+", "%20");
    }

    private static String b64(byte[] b) {
        return Base64.getEncoder().encodeToString(b);
    }
}
