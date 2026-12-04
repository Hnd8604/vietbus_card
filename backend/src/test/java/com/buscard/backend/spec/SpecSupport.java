package com.buscard.backend.spec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import com.buscard.backend.BusCardBackendApplication;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.MissingNode;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PrivateKey;
import java.security.SecureRandom;
import java.security.Signature;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.IntFunction;
import org.junit.jupiter.api.AfterEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;

/**
 * Test API rút ra từ đặc tả, qua HTTP thật với server cổng ngẫu nhiên và chuỗi bảo mật thật. Thẻ được
 * mô phỏng bằng cặp khóa RSA-1024 phần mềm, ký bản ghi theo bố cục 40 byte của thẻ, được mã hóa ở đây
 * độc lập với codec của mã sản phẩm.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        classes = {BusCardBackendApplication.class, SpecClockConfig.class})
abstract class SpecSupport {

    static final String ADMIN = "admin";
    static final String KIOSK = "kiosk";
    static final String TERMINAL = "terminal";

    // Hằng số giao thức thẻ (giao thức applet), viết lại ở đây thay vì import.
    static final int TOP_UP = 1;
    static final int TAP_IN = 2;
    static final int TAP_OUT = 3;
    static final int BUY_PASS = 4;
    static final int FLAG_PASS_USED = 0x01;
    static final int FLAG_PENALTY = 0x02;
    static final int PASS_SINGLE = 1;
    static final int PASS_INTERLINE = 2;
    static final int INS_UNBLOCK_PIN = 0x22;
    static final int INS_TOP_UP = 0x40;
    static final int INS_BUY_PASS = 0x43;
    static final int INS_SET_STATUS = 0x50;
    static final int INS_UPDATE_PARAMS = 0x51;
    static final int INS_ACTIVATE = 0x61;
    static final int CHIP_ACTIVE = 3;
    static final int CHIP_LOCKED = 4;
    static final int CHIP_REVOKED = 5;

    /** Các tuyến tạo sẵn (GET /api/routes "giữ như hiện có"). */
    static final int FLAT_ROUTE = 1;
    static final int DISTANCE_ROUTE = 86;

    static final ObjectMapper JSON = new ObjectMapper();
    static final HttpClient HTTP = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
    private static final Map<String, String> TOKENS = new ConcurrentHashMap<>();
    private static final AtomicInteger SEQ = new AtomicInteger();
    private static final SecureRandom RANDOM = new SecureRandom();

    @LocalServerPort
    protected int port;

    /** Q2: khi đã đặt, gửi dưới dạng {@code X-Card-Session} (PIN của chủ thẻ đã được xác thực tại máy bán vé). */
    String cardSession;

    @Autowired
    protected MutableClock clock;

    @AfterEach
    void restoreClock() {
        if (clock.moved()) {
            clock.reset();
            // Đăng nhập khi đồng hồ đã bị dời sẽ xóa các token trông như đã hết hạn tại thời điểm đó.
            TOKENS.keySet().removeIf(k -> k.startsWith(port + ":"));
        }
    }

    /** Dời đồng hồ server và quên các token đã lưu đệm, vì chúng có thể không hợp lệ tại thời điểm đó. */
    void travelTo(LocalDateTime local) {
        clock.freezeAt(local);
        TOKENS.keySet().removeIf(k -> k.startsWith(port + ":"));
    }

    // ------------------------------------------------------------------ HTTP

    record Res(int status, JsonNode body, String raw) {
        Res expect(int expected) {
            assertEquals(expected, status, () -> "unexpected status, body: " + raw);
            if (expected >= 400) {
                assertTrue(body.path("error").isTextual(), () -> "error body {\"error\":...} expected: " + raw);
            }
            return this;
        }

        JsonNode at(String field) {
            return body.path(field);
        }

        String text(String field) {
            JsonNode n = body.path(field);
            return n.isNull() || n.isMissingNode() ? null : n.asText();
        }

        long num(String field) {
            return body.path(field).asLong();
        }
    }

    Res send(String token, String method, String path, String body, String contentType) {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .timeout(Duration.ofSeconds(60));
        if (token != null) {
            b.header("Authorization", "Bearer " + token);
        }
        if (cardSession != null) {
            b.header("X-Card-Session", cardSession);
        }
        if (body != null) {
            b.header("Content-Type", contentType == null ? "application/json" : contentType);
            b.method(method, HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8));
        } else {
            b.method(method, HttpRequest.BodyPublishers.noBody());
        }
        try {
            HttpResponse<String> r = HTTP.send(b.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            JsonNode node;
            try {
                node = r.body().isEmpty() ? MissingNode.getInstance() : JSON.readTree(r.body());
            } catch (Exception notJson) {
                node = MissingNode.getInstance();
            }
            return new Res(r.statusCode(), node, r.body());
        } catch (Exception e) {
            throw new IllegalStateException(method + " " + path, e);
        }
    }

    Res callAs(String token, String method, String path, Object body) {
        return send(token, method, path, body == null ? null : toJson(body), null);
    }

    Res call(String user, String method, String path, Object body) {
        return callAs(user == null ? null : token(user), method, path, body);
    }

    Res get(String user, String path) {
        return call(user, "GET", path, null);
    }

    Res post(String user, String path, Object body) {
        return call(user, "POST", path, body);
    }

    Res put(String user, String path, Object body) {
        return call(user, "PUT", path, body);
    }

    Res delete(String user, String path) {
        return call(user, "DELETE", path, null);
    }

    static String toJson(Object body) {
        if (body instanceof String s) {
            return s;
        }
        try {
            return JSON.writeValueAsString(body);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    static String enc(String s) {
        return URLEncoder.encode(s, StandardCharsets.UTF_8);
    }

    Res login(String username, String password) {
        Map<String, Object> m = new HashMap<>();
        m.put("username", username);
        m.put("password", password);
        return callAs(null, "POST", "/api/auth/login", m);
    }

    /** Token lưu đệm cho một trong các người vận hành tạo sẵn. */
    String token(String user) {
        return TOKENS.computeIfAbsent(port + ":" + user, k -> freshToken(user));
    }

    String freshToken(String user) {
        return login(user, user + "123").expect(200).text("token");
    }

    /** Chạy {@code n} lời gọi cùng lúc và trả về kết quả theo thứ tự chỉ số. */
    static <T> List<T> concurrently(int n, IntFunction<Callable<T>> task) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(n);
        try {
            CountDownLatch gate = new CountDownLatch(1);
            List<Future<T>> futures = new ArrayList<>();
            for (int i = 0; i < n; i++) {
                Callable<T> c = task.apply(i);
                futures.add(pool.submit(() -> {
                    gate.await();
                    return c.call();
                }));
            }
            gate.countDown();
            List<T> out = new ArrayList<>();
            for (Future<T> f : futures) {
                out.add(f.get(120, TimeUnit.SECONDS));
            }
            return out;
        } finally {
            pool.shutdownNow();
        }
    }

    // ------------------------------------------------------------------ thời gian

    /** Đồng hồ thẻ chính xác đến phút. */
    LocalDateTime now() {
        return LocalDateTime.now(clock).truncatedTo(ChronoUnit.MINUTES);
    }

    LocalDate today() {
        return LocalDate.now(clock);
    }

    // ------------------------------------------------------------------ dữ liệu mẫu

    static String newCardId() {
        return String.format("SP%06d%04d", SEQ.incrementAndGet(), RANDOM.nextInt(10_000));
    }

    static int seq() {
        return SEQ.incrementAndGet();
    }

    Map<String, Object> passengerBody(String name, String category) {
        Map<String, Object> m = new HashMap<>();
        m.put("fullName", name);
        m.put("dateOfBirth", "1990-02-03");
        m.put("phone", "0987654321");
        m.put("category", category);
        return m;
    }

    long passenger(String category) {
        return post(ADMIN, "/api/passengers", passengerBody("Trần Thị Spec " + seq(), category)).expect(200).num("id");
    }

    Map<String, Object> cardBody(SimCard c, String category, Long passengerId, LocalDate expiry) {
        Map<String, Object> m = new HashMap<>();
        m.put("cardId", c.id);
        m.put("publicKeyBase64", c.publicKeyBase64());
        m.put("category", category);
        m.put("cardExpiry", expiry.toString());
        m.put("passengerId", passengerId);
        return m;
    }

    /** Đã đăng ký với hành khách thuộc đối tượng đó, chưa kích hoạt. */
    SimCard newCard(String category) {
        return newCard(category, today().plusYears(2));
    }

    SimCard newCard(String category, LocalDate expiry) {
        long p = passenger(category);
        SimCard c = new SimCard(newCardId());
        post(ADMIN, "/api/cards", cardBody(c, category, p, expiry)).expect(200);
        c.passengerId = p;
        return c;
    }

    SimCard anonymousCard() {
        SimCard c = new SimCard(newCardId());
        post(ADMIN, "/api/cards", cardBody(c, "NORMAL", null, today().plusYears(2))).expect(200);
        return c;
    }

    SimCard activeCard(String category) {
        SimCard c = newCard(category);
        activate(c.id);
        return c;
    }

    SimCard activeCard() {
        return activeCard("NORMAL");
    }

    void activate(String cardId) {
        sync(ADMIN, cardId, "ACTIVE", "NONE").expect(200);
    }

    Res sync(String user, String cardId, String state, String lockReason) {
        Map<String, Object> m = new HashMap<>();
        m.put("state", state);
        m.put("lockReason", lockReason);
        return put(user, "/api/cards/" + cardId + "/sync", m);
    }

    Res act(String cardId, String action) {
        return post(ADMIN, "/api/cards/" + cardId + "/" + action, Map.of("reason", "spec " + action));
    }

    JsonNode card(String cardId) {
        return get(ADMIN, "/api/cards/" + cardId).expect(200).body();
    }

    JsonNode blacklistEntry(String cardId) {
        for (JsonNode e : get(ADMIN, "/api/blacklist").expect(200).body()) {
            if (cardId.equals(e.path("cardId").asText())) {
                return e;
            }
        }
        return null;
    }

    String blacklistSource(String cardId) {
        JsonNode e = blacklistEntry(cardId);
        return e == null ? null : e.path("source").asText();
    }

    List<JsonNode> txOf(String cardId) {
        List<JsonNode> out = new ArrayList<>();
        get(ADMIN, "/api/transactions/card/" + cardId).expect(200).body().forEach(out::add);
        return out;
    }

    JsonNode txAt(String cardId, long counter) {
        for (JsonNode t : txOf(cardId)) {
            if (t.path("txCounter").asLong() == counter) {
                return t;
            }
        }
        return null;
    }

    static String anomaly(JsonNode tx) {
        JsonNode a = tx.path("anomaly");
        return a.isNull() || a.isMissingNode() ? null : a.asText();
    }

    static boolean hasAnomaly(JsonNode tx, String code) {
        String a = anomaly(tx);
        return a != null && List.of(a.split(",")).contains(code);
    }

    // ------------------------------------------------------------------ bên phát hành

    static byte[] topUpPayload(long amount, LocalDateTime t) {
        ByteBuffer b = ByteBuffer.allocate(10);
        b.putInt((int) amount);
        b.put(dateTime(t));
        return b.array();
    }

    static byte[] challenge() {
        byte[] c = new byte[16];
        RANDOM.nextBytes(c);
        return c;
    }

    Res sign(String user, String cardId, int ins, byte[] payload, String purpose) {
        return sign(user, cardId, ins, challenge(), payload, purpose);
    }

    Res sign(String user, String cardId, int ins, byte[] challenge, byte[] payload, String purpose) {
        Map<String, Object> m = new HashMap<>();
        m.put("cardId", cardId);
        m.put("ins", ins);
        m.put("challengeBase64", b64(challenge));
        m.put("payloadBase64", payload == null ? null : b64(payload));
        m.put("purpose", purpose);
        return post(user, "/api/issuer/sign", m);
    }

    /** Q2: passType(1) route(2) newExpiry(4) price(4) dateTime(6). */
    static byte[] passPayload(int type, int route, LocalDate expiry, long price, LocalDateTime t) {
        ByteBuffer b = ByteBuffer.allocate(17);
        b.put((byte) type).putShort((short) route);
        b.put(new byte[] {(byte) (expiry.getYear() >> 8), (byte) expiry.getYear(), (byte) expiry.getMonthValue(),
                (byte) expiry.getDayOfMonth()});
        b.putInt((int) price).put(dateTime(t));
        return b.array();
    }

    /** Q2: lần mua vé tháng phải được bên phát hành ký, giống như nạp tiền. */
    Res signPass(String user, String cardId, int type, int route, LocalDate expiry, long price, LocalDateTime t,
                 String purpose) {
        return sign(user, cardId, INS_BUY_PASS, passPayload(type, route, expiry, price, t), purpose);
    }

    /** Q2: chủ thẻ nhập PIN; thẻ ký INTERNAL_AUTH P1=01 trên chuỗi thử thách của backend. */
    void asHolderOf(SimCard c) {
        byte[] ch = Base64.getDecoder().decode(get(KIOSK, "/api/cards/" + c.id + "/challenge").expect(200)
                .text("challengeBase64"));
        byte[] id = Arrays.copyOf(c.id.getBytes(StandardCharsets.US_ASCII), 16);
        byte[] msg = ByteBuffer.allocate(16 + 16 + 4 + 1).put(ch).put(id).putInt((int) c.counter).put((byte) 1).array();
        cardSession = post(KIOSK, "/api/cards/" + c.id + "/holder-session", Map.of("challengeBase64", b64(ch),
                "signatureBase64", b64(rsaSign(c.keys.getPrivate(), msg)), "txCounter", c.counter)).expect(200)
                .text("token");
    }

    /** Q2: máy bán vé truy cập hành khách qua phiên chủ thẻ trên một trong các thẻ của người đó. */
    SimCard asHolderOfPassenger(long passengerId, String category) {
        SimCard c = new SimCard(newCardId());
        post(ADMIN, "/api/cards", cardBody(c, category, passengerId, today().plusYears(1))).expect(200);
        activate(c.id);
        asHolderOf(c);
        return c;
    }

    Res signTopUp(String user, String cardId, long amount, LocalDateTime t) {
        return sign(user, cardId, INS_TOP_UP, topUpPayload(amount, t), null);
    }

    /** Việc máy bán vé làm: bên phát hành ký TOP_UP, thẻ chạy nó, bản ghi được gửi lên. */
    Res topUp(SimCard c, long amount, LocalDateTime t) {
        signTopUp(KIOSK, c.id, amount, t).expect(200);
        return postRec(KIOSK, c.next(TOP_UP, amount, 0, 0, t, 0));
    }

    // ------------------------------------------------------------------ bản ghi

    static String b64(byte[] b) {
        return Base64.getEncoder().encodeToString(b);
    }

    static byte[] dateTime(LocalDateTime t) {
        return new byte[] {(byte) (t.getYear() >> 8), (byte) t.getYear(), (byte) t.getMonthValue(),
                (byte) t.getDayOfMonth(), (byte) t.getHour(), (byte) t.getMinute()};
    }

    /** cardId(16) counter(4) type(1) amount(4) balanceAfter(4) route(2) station(2) dateTime(6) flags(1). */
    static byte[] encode(String cardId, long counter, int type, long amount, long balanceAfter, int route, int station,
                         LocalDateTime t, int flags) {
        ByteBuffer b = ByteBuffer.allocate(40);
        byte[] id = cardId.getBytes(StandardCharsets.US_ASCII);
        b.put(id).put(new byte[16 - id.length]);
        b.putInt((int) counter).put((byte) type).putInt((int) amount).putInt((int) balanceAfter);
        b.putShort((short) route).putShort((short) station).put(dateTime(t)).put((byte) flags);
        assertEquals(40, b.position());
        return b.array();
    }

    static byte[] rsaSign(PrivateKey key, byte[] data) {
        try {
            Signature s = Signature.getInstance("SHA256withRSA");
            s.initSign(key);
            s.update(data);
            return s.sign();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    static KeyPair rsa1024() {
        try {
            KeyPairGenerator g = KeyPairGenerator.getInstance("RSA");
            g.initialize(1024);
            return g.generateKeyPair();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    /** Bản ghi có chữ ký đúng như thẻ sẽ phát ra. */
    record Rec(long counter, long balanceAfter, byte[] raw, byte[] sig) {
        Map<String, Object> body() {
            Map<String, Object> m = new HashMap<>();
            m.put("rawBase64", b64(raw));
            m.put("signatureBase64", b64(sig));
            return m;
        }
    }

    Res postRec(String user, Rec r) {
        return post(user, "/api/transactions", r.body());
    }

    Res postPass(String user, Rec r, String passType, Integer passRoute, LocalDate passExpiry) {
        Map<String, Object> m = r.body();
        m.put("passType", passType);
        m.put("passRoute", passRoute);
        m.put("passExpiry", passExpiry == null ? null : passExpiry.toString());
        return post(user, "/api/transactions", m);
    }

    /** Bản thay thế bằng phần mềm cho một chip: cặp khóa, số dư và bộ đếm riêng, không gì khác. */
    static final class SimCard {
        final String id;
        final KeyPair keys;
        long balance;
        long counter;
        Long passengerId;

        SimCard(String id) {
            this(id, rsa1024());
        }

        SimCard(String id, KeyPair keys) {
            this.id = id;
            this.keys = keys;
        }

        String publicKeyBase64() {
            return b64(keys.getPublic().getEncoded());
        }

        /** Chạy một thao tác trên chip: TOP_UP thì cộng, mọi thứ khác thì trừ. */
        Rec next(int type, long amount, int route, int station, LocalDateTime t, int flags) {
            long after = type == TOP_UP ? balance + amount : balance - amount;
            if (after < 0) {
                fail("simulated chip would refuse: balance " + balance + ", amount " + amount);
            }
            counter++;
            balance = after;
            return signedRec(counter, type, amount, after, route, station, t, flags);
        }

        /** Nội dung bất kỳ, ký bằng khóa của thẻ này, không đụng đến trạng thái mô phỏng. */
        Rec signedRec(long counter, int type, long amount, long after, int route, int station, LocalDateTime t,
                      int flags) {
            byte[] raw = encode(id, counter, type, amount, after, route, station, t, flags);
            return new Rec(counter, after, raw, rsaSign(keys.getPrivate(), raw));
        }
    }

    // ------------------------------------------------------------------ kiểm toán

    long maxAuditId() {
        JsonNode items = get(ADMIN, "/api/audit-logs?page=0&size=1").expect(200).at("items");
        return items.isEmpty() ? 0 : items.get(0).path("id").asLong();
    }

    /** Các mục kiểm toán có id lớn hơn {@code afterId}, mới nhất trước. */
    List<JsonNode> auditSince(long afterId) {
        List<JsonNode> out = new ArrayList<>();
        for (int page = 0; ; page++) {
            JsonNode items = get(ADMIN, "/api/audit-logs?page=" + page + "&size=200").expect(200).at("items");
            boolean older = false;
            for (JsonNode e : items) {
                if (e.path("id").asLong() > afterId) {
                    out.add(e);
                } else {
                    older = true;
                }
            }
            if (older || items.size() < 200) {
                return out;
            }
        }
    }
}
