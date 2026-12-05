package com.buscard.desktop.support;

import com.buscard.common.CardCodec;
import com.buscard.common.CardConstants;
import com.buscard.common.CardConstants.CardState;
import com.buscard.common.CardConstants.Category;
import com.buscard.common.CardConstants.PassType;
import com.buscard.common.CardIds;
import com.buscard.common.RsaKeys;
import com.buscard.common.TxRecord;
import com.buscard.desktop.net.BackendClient;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.Executors;
import java.util.function.Predicate;

/** Backend trong bộ nhớ trả lời theo docs/API.md, có các công tắc để cố ý gây lỗi. */
public final class FakeBackend implements AutoCloseable {

    public static final class HttpError extends RuntimeException {
        final int status;

        public HttpError(int status, String message) {
            super(message);
            this.status = status;
        }
    }

    public record Ticket(String cardId, long amount, LocalDateTime time, boolean transfer) {
    }

    /** BUY_PASS đã ký nhưng chưa được bản ghi nào khớp. */
    public record PassTicket(String cardId, PassType type, int route, LocalDate expiry, long price, LocalDateTime time,
                             boolean transfer) {
    }

    public final List<PassTicket> passTickets = Collections.synchronizedList(new ArrayList<>());
    /** Chuỗi thử thách backend chưa dùng theo từng thẻ. */
    public final Map<String, List<String>> challenges = new HashMap<>();
    /** Token phiên chủ thẻ -> id thẻ. */
    public final Map<String, String> holderSessions = new HashMap<>();
    /** Báo cáo gian lận đã nhận, theo thẻ. */
    public final List<String> fraudReports = Collections.synchronizedList(new ArrayList<>());
    /** Thẻ của phiên chủ thẻ gửi kèm yêu cầu đang xử lý (việc xử lý được tuần tự hóa). */
    private String holderCard;

    public static final class CardRow {
        public String cardId;
        public Long passengerId;
        public String key;
        public String state = "PERSONALIZED";
        public String lockReason = "NONE";
        public String adminStatus = "NORMAL";
        public String category;
        public LocalDate cardExpiry;
        public long balance;
        public String passType = "NONE";
        public int passRoute;
        public String passExpiry;
        public long lastTxCounter;
        public String replacedBy;
        public String replaces;
        public long pendingTransfer;
        public Map<String, Object> transferPass;
        public boolean categoryPendingOnChip;
    }

    public final ObjectMapper json = BackendClient.newMapper();
    public final KeyPair issuerKeys = RsaKeys.generate1024();
    public final Map<Long, Map<String, Object>> passengers = new TreeMap<>();
    public final Map<Long, byte[]> photos = new HashMap<>();
    public final Map<String, CardRow> cards = new TreeMap<>();
    public final Map<String, Map<String, Object>> blacklist = new TreeMap<>();
    /** Bản ghi đã chấp nhận theo "cardId#counter", theo thứ tự đến. */
    public final Map<String, TxRecord> accepted = new LinkedHashMap<>();
    /** Mọi POST giao dịch đã nhận, được chấp nhận hay không. */
    public final List<TxRecord> received = Collections.synchronizedList(new ArrayList<>());
    public final List<Map<String, Object>> routes = new ArrayList<>();
    public final List<String> requests = Collections.synchronizedList(new ArrayList<>());
    public final List<JsonNode> signRequests = Collections.synchronizedList(new ArrayList<>());
    public final List<JsonNode> syncBodies = Collections.synchronizedList(new ArrayList<>());
    public final Map<String, String> tokens = new HashMap<>();
    /** Token -> tên đăng nhập. */
    public final Map<String, String> tokenUsers = new HashMap<>();

    /** Tài khoản đăng nhập (docs/API.md "Quản lý tài khoản"). */
    public static final class Account {
        public String username;
        public String password;
        public String role;
        public String fullName;
        public boolean enabled = true;
        public boolean mustChangePassword;
        public Integer routeId;
        public Long passengerId;

        public Account(String username, String password, String role) {
            this.username = username;
            this.password = password;
            this.role = role;
        }
    }

    public final Map<String, Account> accounts = new TreeMap<>(Map.of(
            "admin", new Account("admin", "admin123", "ADMIN"),
            "kiosk", new Account("kiosk", "kiosk123", "KIOSK"),
            "terminal", new Account("terminal", "terminal123", "TERMINAL")));
    /** TOP_UP đã ký nhưng chưa được bản ghi nào dùng. */
    public final List<Ticket> tickets = Collections.synchronizedList(new ArrayList<>());
    public long interlinePrice = 280_000;

    private final Map<String, Integer> failures = new HashMap<>();
    private final HttpServer server;
    private volatile boolean down;
    private long ids = 1;
    private long passengerIds = 1;

    public FakeBackend() {
        routes.add(route(1, "01", "Tuyến 01: Gia Lâm - Yên Nghĩa", "FLAT", 7_000, 0, 7_000, 140_000,
                List.of("Bến xe Gia Lâm", "Cầu Chương Dương", "Bến xe Yên Nghĩa")));
        routes.add(route(32, "32", "Tuyến 32: Giáp Bát - Nhổn", "FLAT", 8_000, 0, 8_000, 160_000,
                List.of("Bến xe Giáp Bát", "Cầu Giấy", "Nhổn")));
        routes.add(route(86, "86", "Tuyến 86: Ga Hà Nội - Nội Bài", "DISTANCE", 5_000, 2_500, 20_000, 250_000,
                List.of("Ga Hà Nội", "Bờ Hồ", "Long Biên", "Âu Cơ", "Cầu Nhật Tân", "Nhà ga T1", "Nhà ga T2")));
        try {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
        server.createContext("/", this::handle);
        server.setExecutor(Executors.newCachedThreadPool(r -> {
            Thread t = new Thread(r, "fake-backend");
            t.setDaemon(true);
            return t;
        }));
        server.start();
    }

    public String url() {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    /** Khi đang sập, kết nối bị ngắt mà không trả lời. */
    public void setDown(boolean down) {
        this.down = down;
    }

    /** Yêu cầu kế tiếp không bao giờ đến backend: thứ gì đó ở giữa trả lời 200 với body này. */
    public volatile String intercept;

    /** Yêu cầu kế tiếp "METHOD path" (tiền tố đường dẫn) trả lời với {@code status}. */
    public void failNext(String methodAndPathPrefix, int status) {
        failures.put(methodAndPathPrefix, status);
    }

    public void expireTokens() {
        tokens.clear();
        tokenUsers.clear();
    }

    public long addPassenger(String name, Category category, byte[] photo) {
        long id = passengerIds++;
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("id", id);
        p.put("fullName", name);
        p.put("dateOfBirth", "2003-05-15");
        p.put("phone", "0912345678");
        p.put("category", category.name());
        p.put("createdAt", "2026-11-21T08:00:00");
        p.put("updatedAt", "2026-11-21T08:00:00");
        passengers.put(id, p);
        if (photo != null) {
            photos.put(id, photo);
        }
        return id;
    }

    private Map<String, Object> route(int id, String code, String name, String mode, long base, long perStation,
                                      long max, long pass, List<String> stations) {
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("routeId", id);
        r.put("code", code);
        r.put("name", name);
        r.put("mode", mode);
        r.put("baseFare", base);
        r.put("farePerStation", perStation);
        r.put("maxFare", max);
        r.put("monthlyPassPrice", pass);
        List<Map<String, Object>> list = new ArrayList<>();
        for (int i = 0; i < stations.size(); i++) {
            list.add(Map.of("stationId", id * 100 + i + 1, "sequenceOrder", i + 1, "name", stations.get(i)));
        }
        r.put("stations", list);
        return r;
    }

    private void handle(HttpExchange ex) {
        try (ex) {
            String path = ex.getRequestURI().getPath();
            String call = ex.getRequestMethod() + " " + path;
            byte[] in = ex.getRequestBody().readAllBytes();
            if (down) {
                return; // đóng mà không phản hồi sẽ làm đứt kết nối
            }
            requests.add(call);
            String foreign = intercept;
            if (foreign != null) {
                intercept = null;
                byte[] page = foreign.getBytes(StandardCharsets.UTF_8);
                ex.sendResponseHeaders(200, page.length);
                ex.getResponseBody().write(page);
                return;
            }
            int status = 200;
            Object body;
            try {
                synchronized (this) {
                    String failing = failures.keySet().stream().filter(call::startsWith).findFirst().orElse(null);
                    if (failing != null) {
                        throw new HttpError(failures.remove(failing), "Lỗi giả lập");
                    }
                    JsonNode node = in.length == 0 ? json.createObjectNode() : json.readTree(in);
                    body = route(ex, ex.getRequestMethod(), path, query(ex), node);
                }
            } catch (HttpError e) {
                status = e.status;
                body = Map.of("error", e.getMessage());
            } catch (RuntimeException e) {
                e.printStackTrace();
                status = 500;
                body = Map.of("error", String.valueOf(e));
            }
            boolean noData = ex.getRequestMethod().equals("DELETE") || path.equals("/api/auth/logout")
                    || path.equals("/api/auth/change-password")
                    || ex.getRequestMethod().equals("PUT") && path.endsWith("/photo");
            if (status == 200 && noData) {
                ex.sendResponseHeaders(204, -1); // docs/API.md: lệnh không có dữ liệu trả 204
                return;
            }
            byte[] out = json.writeValueAsBytes(body);

            ex.getResponseHeaders().set("Content-Type", "application/json");
            ex.sendResponseHeaders(status, out.length);
            ex.getResponseBody().write(out);
        } catch (IOException ignored) {
            // client đã bỏ đi
        }
    }

    private static Map<String, String> query(HttpExchange ex) {
        Map<String, String> q = new HashMap<>();
        String raw = ex.getRequestURI().getRawQuery();
        if (raw != null) {
            for (String part : raw.split("&")) {
                String[] kv = part.split("=", 2);
                q.put(kv[0], URLDecoder.decode(kv[1], StandardCharsets.UTF_8));
            }
        }
        return q;
    }

    private Object route(HttpExchange ex, String method, String path, Map<String, String> q, JsonNode in) {
        if (path.equals("/api/health")) {
            return Map.of("status", "UP");
        }
        if (path.equals("/api/auth/login")) {
            return login(in);
        }
        String auth = ex.getRequestHeaders().getFirst("Authorization");
        String token = auth == null ? "" : auth.replace("Bearer ", "");
        String role = tokens.get(token);
        if (role == null) {
            throw new HttpError(401, "Chưa đăng nhập");
        }
        String session = ex.getRequestHeaders().getFirst("X-Card-Session");
        holderCard = session == null ? null : holderSessions.get(session);
        String[] p = path.substring("/api/".length()).split("/");
        Account me = accounts.get(tokenUsers.get(token));
        if (me != null && me.mustChangePassword && !p[0].equals("auth")) {
            throw new HttpError(403, "Cần đổi mật khẩu trước khi tiếp tục");
        }
        // hành khách chỉ vào được cổng hành khách; nhân viên không vào được cổng hành khách
        if (role.equals("PASSENGER") != p[0].equals("portal") && !p[0].equals("auth")) {
            throw new HttpError(403, "Không đủ quyền thực hiện thao tác này");
        }
        if (p[0].equals("cards") && p.length >= 3 && p[2].equals("portal-account")) {
            CardRow c = cards.get(p[1]);
            if (c == null) {
                throw new HttpError(404, "Thẻ không tồn tại");
            }
            return portalAccount(role, method, c, p, in);
        }
        return switch (p[0]) {
            case "auth" -> auth(token, me, method, p, in);
            case "users" -> users(role, method, p, q, in);
            case "portal" -> portal(me, method, p, q, in);
            case "issuer" -> p[1].equals("sign") ? sign(role, in) : publicKey(role);
            case "passengers" -> passengers(role, method, p, q, in);
            case "cards" -> cards(role, method, p, q, in);
            case "blacklist" -> blacklist(role, method, p, in);
            case "transactions" -> transactions(role, method, p, q, in);
            case "trips" -> {
                if (role.equals("KIOSK") && !holds(q.get("cardId"))) {
                    throw new HttpError(403, "Cần phiên chủ thẻ");
                }
                List<Map<String, Object>> trips = sample("trips").stream()
                        .filter(t -> q.get("cardId") == null || q.get("cardId").equals(t.get("cardId")))
                        .filter(t -> q.get("routeId") == null
                                || q.get("routeId").equals(String.valueOf(t.get("routeId"))))
                        .toList();
                yield Map.of("items", trips, "total", trips.size());
            }
            case "reports" -> {
                require(role, "ADMIN");
                yield sample(p[1]) instanceof List<?> l && p[1].equals("summary") && !l.isEmpty() ? l.get(0)
                        : sample(p[1]);
            }
            case "audit-logs" -> {
                require(role, "ADMIN");
                yield Map.of("items", sample("audit"), "total", sample("audit").size());
            }
            case "routes" -> routes(role, method, p, in);
            case "passes" -> quote(q);
            default -> throw new HttpError(404, "Không có " + path);
        };
    }

    /** Câu trả lời soạn sẵn cho báo cáo, chuyến đi và kiểm toán. */
    public final Map<String, List<Map<String, Object>>> samples = new HashMap<>();

    private List<Map<String, Object>> sample(String name) {
        return samples.getOrDefault(name, List.of());
    }

    public final Map<String, Integer> loginFailures = new HashMap<>();

    private Object login(JsonNode in) {
        String user = in.path("username").asText().trim().toLowerCase(java.util.Locale.ROOT);
        if (loginFailures.getOrDefault(user, 0) >= 5) {
            throw new HttpError(429, "Tài khoản tạm khóa");
        }
        Account a = accounts.get(user);
        if (a == null || !in.path("password").asText().equals(a.password)) {
            loginFailures.merge(user, 1, Integer::sum);
            throw new HttpError(401, "Sai tên đăng nhập hoặc mật khẩu");
        }
        loginFailures.remove(user);
        if (!a.enabled) {
            throw new HttpError(401, "Tài khoản đã bị vô hiệu hóa, liên hệ quản trị viên");
        }
        String token = "t-" + user + "-" + ids++;
        tokens.put(token, a.role);
        tokenUsers.put(token, user);
        Map<String, Object> m = me(a);
        m.put("token", token);
        m.put("expiresAt", "2099-01-01T00:00:00");
        return m;
    }

    private static Map<String, Object> me(Account a) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("username", a.username);
        m.put("role", a.role);
        m.put("fullName", a.fullName);
        m.put("mustChangePassword", a.mustChangePassword);
        m.put("routeId", a.routeId);
        m.put("passengerId", a.passengerId);
        return m;
    }

    private Map<String, Object> userDto(Account a) {
        Map<String, Object> m = me(a);
        m.put("enabled", a.enabled);
        m.put("createdAt", "2026-12-01T08:00:00");
        m.put("updatedAt", "2026-12-01T08:00:00");
        return m;
    }

    private void revoke(String username) {
        tokenUsers.entrySet().removeIf(e -> {
            if (e.getValue().equals(username)) {
                tokens.remove(e.getKey());
                return true;
            }
            return false;
        });
    }

    private static void checkPassword(String username, String password) {
        if (password == null || password.length() < 8 || password.length() > 200
                || password.trim().equalsIgnoreCase(username)) {
            throw new HttpError(400, "Mật khẩu phải dài từ 8 đến 200 ký tự");
        }
    }

    private Object auth(String token, Account me, String method, String[] p, JsonNode in) {
        switch (p.length < 2 ? "" : p[1]) {
            case "logout" -> {
                tokens.remove(token);
                tokenUsers.remove(token);
                return Map.of();
            }
            case "me" -> {
                return me(me);
            }
            case "change-password" -> {
                if (!in.path("oldPassword").asText().equals(me.password)) {
                    throw new HttpError(400, "Mật khẩu hiện tại không đúng");
                }
                String fresh = in.path("newPassword").asText();
                checkPassword(me.username, fresh);
                if (fresh.equals(me.password)) {
                    throw new HttpError(400, "Mật khẩu mới phải khác mật khẩu hiện tại");
                }
                me.password = fresh;
                me.mustChangePassword = false;
                tokenUsers.entrySet().removeIf(e -> {
                    if (e.getValue().equals(me.username) && !e.getKey().equals(token)) {
                        tokens.remove(e.getKey());
                        return true;
                    }
                    return false;
                });
                return Map.of();
            }
            default -> throw new HttpError(404, "Không có đường dẫn");
        }
    }

    private Object users(String role, String method, String[] p, Map<String, String> q, JsonNode in) {
        require(role, "ADMIN");
        if (p.length == 1 && method.equals("GET")) {
            List<Object> items = accounts.values().stream()
                    .filter(a -> q.get("role") == null || q.get("role").equals(a.role))
                    .filter(a -> q.get("q") == null || a.username.contains(q.get("q")))
                    .map(a -> (Object) userDto(a)).toList();
            return Map.of("items", items, "total", items.size());
        }
        if (p.length == 1) {
            String name = in.path("username").asText().toLowerCase(java.util.Locale.ROOT);
            String newRole = in.path("role").asText();
            if (newRole.equals("PASSENGER")) {
                throw new HttpError(400, "Tài khoản hành khách được tạo tại quầy");
            }
            if (accounts.containsKey(name)) {
                throw new HttpError(409, "Tên đăng nhập đã được dùng: " + name);
            }
            checkPassword(name, in.path("password").asText());
            Account a = new Account(name, in.path("password").asText(), newRole);
            a.fullName = in.path("fullName").asText();
            a.mustChangePassword = true;
            a.routeId = in.path("routeId").isNumber() ? in.path("routeId").asInt() : null;
            accounts.put(name, a);
            return userDto(a);
        }
        Account a = accounts.get(p[1]);
        if (a == null) {
            throw new HttpError(404, "Không tìm thấy tài khoản");
        }
        if (p.length == 3 && p[2].equals("reset-password")) {
            if (a.role.equals("PASSENGER")) {
                throw new HttpError(400, "Đặt lại tại quầy");
            }
            checkPassword(a.username, in.path("password").asText());
            a.password = in.path("password").asText();
            a.mustChangePassword = true;
            revoke(a.username);
            return userDto(a);
        }
        String newRole = in.path("role").asText();
        if (!newRole.equals(a.role) && (newRole.equals("PASSENGER") || a.role.equals("PASSENGER"))) {
            throw new HttpError(400, "Không thể chuyển giữa tài khoản hành khách và nhân viên");
        }
        Integer route = in.path("routeId").isNumber() ? in.path("routeId").asInt() : null;
        boolean enabled = in.path("enabled").asBoolean();
        boolean changed = !newRole.equals(a.role) || !enabled || !java.util.Objects.equals(route, a.routeId);
        a.fullName = in.path("fullName").asText();
        a.role = newRole;
        a.enabled = enabled;
        a.routeId = route;
        if (changed) {
            revoke(a.username);
        }
        return userDto(a);
    }

    private Object portalAccount(String role, String method, CardRow c, String[] p, JsonNode in) {
        require(role, "ADMIN", "KIOSK");
        if (!holds(c.cardId)) {
            throw new HttpError(403, "Cần phiên chủ thẻ (nhập PIN trên thẻ) cho thẻ " + c.cardId);
        }
        Account existing = accounts.values().stream()
                .filter(a -> c.passengerId != null && c.passengerId.equals(a.passengerId)).findFirst().orElse(null);
        if (p.length == 4) { // reset-password
            if (existing == null) {
                throw new HttpError(404, "Hành khách chưa có tài khoản");
            }
            checkPassword(existing.username, in.path("password").asText());
            existing.password = in.path("password").asText();
            revoke(existing.username);
            return portalAccountDto(existing);
        }
        if (method.equals("GET")) {
            if (existing == null) {
                throw new HttpError(404, "Hành khách chưa có tài khoản");
            }
            return portalAccountDto(existing);
        }
        if (existing != null) {
            throw new HttpError(409, "Hành khách đã có tài khoản: " + existing.username);
        }
        String name = in.path("username").asText().toLowerCase(java.util.Locale.ROOT);
        if (accounts.containsKey(name)) {
            throw new HttpError(409, "Tên đăng nhập đã được dùng: " + name);
        }
        checkPassword(name, in.path("password").asText());
        Account a = new Account(name, in.path("password").asText(), "PASSENGER");
        a.passengerId = c.passengerId;
        a.fullName = (String) passengers.get(c.passengerId).get("fullName");
        accounts.put(name, a);
        return portalAccountDto(a);
    }

    private static Map<String, Object> portalAccountDto(Account a) {
        return Map.of("username", a.username, "enabled", a.enabled, "createdAt", "2026-12-01T08:00:00");
    }

    private Object portal(Account me, String method, String[] p, Map<String, String> q, JsonNode in) {
        List<CardRow> mine = cards.values().stream()
                .filter(c -> me.passengerId != null && me.passengerId.equals(c.passengerId)).toList();
        if (p.length == 2 && p[1].equals("me")) {
            Map<String, Object> passenger = passengers.get(me.passengerId);
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("username", me.username);
            m.put("fullName", passenger.get("fullName"));
            m.put("passengerId", me.passengerId);
            m.put("category", passenger.get("category"));
            m.put("cards", mine.stream().map(this::portalCard).toList());
            return m;
        }
        if (p.length == 2 && p[1].equals("trips")) {
            List<Map<String, Object>> trips = sample("trips").stream()
                    .filter(t -> mine.stream().anyMatch(c -> c.cardId.equals(t.get("cardId"))))
                    .filter(t -> q.get("cardId") == null || q.get("cardId").equals(t.get("cardId")))
                    .toList();
            return Map.of("items", trips, "total", trips.size());
        }
        CardRow c = p.length >= 4 ? mine.stream().filter(x -> x.cardId.equals(p[2])).findFirst().orElse(null) : null;
        if (c == null) {
            throw new HttpError(404, "Không tìm thấy thẻ");
        }
        if (p[3].equals("transactions")) {
            List<Object> items = accepted.values().stream().filter(t -> t.cardId().equals(c.cardId))
                    .sorted((a, b) -> Long.compare(b.counter(), a.counter()))
                    .map(t -> (Object) txDto(t)).toList();
            return Map.of("items", items, "total", items.size());
        }
        if (!in.path("password").asText().equals(me.password)) {
            throw new HttpError(400, "Mật khẩu hiện tại không đúng");
        }
        if (c.adminStatus.equals("LOST")) {
            throw new HttpError(409, "Thẻ đã được báo mất");
        }
        c.adminStatus = "LOST";
        block(c.cardId, "Hành khách tự báo mất qua tài khoản", "LOST");
        return portalCard(c);
    }

    private Map<String, Object> portalCard(CardRow c) {
        Map<String, Object> m = new LinkedHashMap<>();
        String status = status(c);
        m.put("cardId", c.cardId);
        m.put("status", status);
        m.put("statusReason", null);
        m.put("category", c.category);
        m.put("cardExpiry", c.cardExpiry);
        m.put("balance", c.balance);
        m.put("lowBalance", c.balance < 20_000);
        m.put("balanceAsOf", accepted.values().stream().filter(t -> t.cardId().equals(c.cardId))
                .map(t -> t.time() + ":00").reduce((a, b) -> b).orElse(null));
        m.put("passType", c.passType);
        m.put("passRoute", c.passRoute);
        m.put("passRouteCode", null);
        m.put("passExpiry", c.passExpiry);
        m.put("passActive", c.passExpiry != null && !LocalDate.parse(c.passExpiry).isBefore(LocalDate.now()));
        m.put("replacedBy", c.replacedBy);
        m.put("canReportLost", !List.of("LOST", "REVOKED", "REPLACED").contains(status));
        return m;
    }

    private Object publicKey(String role) {
        require(role, "ADMIN", "KIOSK");
        return Map.of("publicKeyBase64", RsaKeys.toBase64(issuerKeys.getPublic()));
    }

    private Object sign(String role, JsonNode in) {
        signRequests.add(in);
        String cardId = in.path("cardId").asText();
        int ins = in.path("ins").asInt();
        byte[] payload = Base64.getDecoder().decode(in.path("payloadBase64").asText());
        CardRow card = cards.get(cardId);
        if (card == null) {
            throw new HttpError(404, "Thẻ không tồn tại");
        }
        boolean transfer = "TRANSFER".equals(in.path("purpose").asText(""));
        boolean kioskMayUpdate = ins == CardConstants.INS_UPDATE_PARAMS && card.categoryPendingOnChip
                && Category.of(payload[0]).name().equals(card.category)
                && card.cardExpiry.equals(CardCodec.readDate(payload, 1));
        if (role.equals("KIOSK") && (ins != CardConstants.INS_TOP_UP && ins != CardConstants.INS_BUY_PASS
                && !kioskMayUpdate || transfer)
                || role.equals("TERMINAL") && (ins != CardConstants.INS_SET_STATUS
                        || payload[0] != CardState.LOCKED.code || !blacklist.containsKey(cardId))) {
            throw new HttpError(403, "Không đủ quyền");
        }
        boolean disables = ins == CardConstants.INS_SET_STATUS
                && (payload[0] == CardState.LOCKED.code || payload[0] == CardState.REVOKED.code);
        if ((card.adminStatus.equals("REVOKED") || card.adminStatus.equals("REPLACED")) && !disables) {
            throw new HttpError(409, "Thẻ đã thu hồi hoặc đã cấp lại, chỉ được khóa hoặc thu hồi chip");
        }
        if (ins == CardConstants.INS_TOP_UP) {
            long amount = CardCodec.readAmount(payload, 0);
            if (!status(card).equals("ACTIVE") || blacklist.containsKey(cardId)) {
                throw new HttpError(409, "Thẻ không hoạt động");
            }
            if (transfer ? amount != card.pendingTransfer || amount == 0 : amount < 1_000 || amount > 5_000_000) {
                throw new HttpError(transfer ? 409 : 400, "Số tiền không hợp lệ");
            }
            tickets.add(new Ticket(cardId, amount, CardCodec.readDateTime(payload, 4), transfer));
        }
        if (ins == CardConstants.INS_BUY_PASS) {
            passTickets.add(authorizePass(card, payload, transfer));
        }
        byte[] sig = RsaKeys.sign(issuerKeys.getPrivate(),
                Base64.getDecoder().decode(in.path("challengeBase64").asText()), CardIds.toBytes(cardId),
                new byte[] {(byte) ins}, payload);
        return Map.of("signatureBase64", Base64.getEncoder().encodeToString(sig));
    }

    /** docs/API.md: giá theo đối tượng ở backend, hạn dùng theo vé tháng đã đối soát, khoản chuyển đúng như đã đề nghị. */
    private PassTicket authorizePass(CardRow card, byte[] payload, boolean transfer) {
        PassType type = PassType.of(payload[0]);
        int route = CardCodec.readU16(payload, 1);
        LocalDate expiry = CardCodec.readDate(payload, 3);
        long price = CardCodec.readAmount(payload, 7);
        LocalDateTime time = CardCodec.readDateTime(payload, 11);
        if (!status(card).equals("ACTIVE") || blacklist.containsKey(card.cardId)) {
            throw new HttpError(409, "Thẻ không hoạt động");
        }
        if (transfer) {
            Map<String, Object> t = card.transferPass;
            if (t == null || price != 0 || !type.name().equals(t.get("passType"))
                    || !expiry.toString().equals(String.valueOf(t.get("passExpiry")))
                    || type == PassType.SINGLE_ROUTE && route != ((Number) t.get("passRoute")).intValue()) {
                throw new HttpError(409, "Không khớp vé chuyển");
            }
            return new PassTicket(card.cardId, type, route, expiry, price, time, true);
        }
        Map<String, String> q = new HashMap<>(Map.of("type", type.name(), "category", card.category));
        if (type == PassType.SINGLE_ROUTE) {
            q.put("routeId", String.valueOf(route));
        }
        @SuppressWarnings("unchecked")
        long quoted = ((Number) ((Map<String, Object>) quote(q)).get("price")).longValue();
        if (price != quoted) {
            throw new HttpError(409, "Giá vé tháng phải là " + quoted);
        }
        LocalDate today = time.toLocalDate();
        boolean same = !card.passType.equals("NONE") && card.passType.equals(type.name())
                && (type == PassType.INTERLINE || card.passRoute == route)
                && !LocalDate.parse(card.passExpiry).isBefore(today);
        LocalDate expected = (same ? LocalDate.parse(card.passExpiry) : today).plusDays(30);
        if (!expiry.equals(expected)) {
            throw new HttpError(409, "Hạn vé phải là " + expected);
        }
        return new PassTicket(card.cardId, type, route, expiry, price, time, false);
    }

    /** Yêu cầu mang phiên chủ thẻ cho {@code cardId}. */
    private boolean holds(String cardId) {
        return cardId != null && cardId.equals(holderCard);
    }

    private boolean holdsPassenger(long passengerId) {
        CardRow c = holderCard == null ? null : cards.get(holderCard);
        return c != null && c.passengerId != null && c.passengerId == passengerId;
    }

    private Object passengers(String role, String method, String[] p, Map<String, String> q, JsonNode in) {
        require(role, "ADMIN", "KIOSK");
        if (role.equals("KIOSK") && (p.length == 1 || !holdsPassenger(Long.parseLong(p[1])))) {
            throw new HttpError(403, "KIOSK cần phiên chủ thẻ của hành khách này");
        }
        if (p.length == 1) {
            if (method.equals("POST")) {
                require(role, "ADMIN");
                long id = addPassenger("", Category.NORMAL, null);
                fill(passengers.get(id), in);
                return passenger(id);
            }
            String text = q.getOrDefault("q", "");
            List<Object> items = passengers.keySet().stream().map(this::passenger)
                    .filter(x -> x.toString().contains(text)).map(Object.class::cast).toList();
            return Map.of("items", items, "total", items.size());
        }
        long id = Long.parseLong(p[1]);
        if (!passengers.containsKey(id)) {
            throw new HttpError(404, "Không có hành khách");
        }
        if (p.length == 3) {
            if (method.equals("PUT")) {
                byte[] jpeg = Base64.getDecoder().decode(in.path("photoBase64").asText());
                if (jpeg.length > 8 * 1024) {
                    throw new HttpError(400, "Ảnh tối đa 8 KB");
                }
                photos.put(id, jpeg);
                return Map.of();
            }
            if (!photos.containsKey(id)) {
                throw new HttpError(404, "Không có ảnh");
            }
            return Map.of("photoBase64", Base64.getEncoder().encodeToString(photos.get(id)));
        }
        if (method.equals("PUT")) {
            if (!role.equals("ADMIN") && !passengers.get(id).get("category").equals(in.path("category").asText())) {
                throw new HttpError(403, "Chỉ ADMIN đổi đối tượng");
            }
            String before = (String) passengers.get(id).get("category");
            fill(passengers.get(id), in);
            if (!before.equals(passengers.get(id).get("category"))) {
                // docs/API.md: đối tượng được áp sang các thẻ của hành khách; chip của chúng nhận nó ở lần tiếp xúc kế tiếp.
                for (CardRow c : cards.values()) {
                    if (c.passengerId != null && c.passengerId == id && !c.adminStatus.equals("REVOKED")
                            && !c.adminStatus.equals("REPLACED")) {
                        c.category = (String) passengers.get(id).get("category");
                        c.categoryPendingOnChip = true;
                    }
                }
            }
        }
        return passenger(id);
    }

    private static void fill(Map<String, Object> row, JsonNode in) {
        for (String f : List.of("fullName", "dateOfBirth", "phone", "category")) {
            row.put(f, in.path(f).asText());
        }
    }

    private Map<String, Object> passenger(long id) {
        Map<String, Object> m = new LinkedHashMap<>(passengers.get(id));
        m.put("hasPhoto", photos.containsKey(id));
        return m;
    }

    public String status(CardRow c) {
        if (!c.adminStatus.equals("NORMAL")) {
            return c.adminStatus;
        }
        return switch (c.state) {
            case "PERSONALIZED" -> "NOT_ACTIVATED";
            case "LOCKED", "REVOKED" -> c.state;
            default -> c.cardExpiry.isBefore(LocalDate.now()) ? "EXPIRED" : "ACTIVE";
        };
    }

    private Map<String, Object> dto(CardRow c, String role) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("cardId", c.cardId);
        if (role.equals("ADMIN") || role.equals("KIOSK") && holds(c.cardId)) {
            m.put("passengerId", c.passengerId);
            m.put("passengerName", c.passengerId == null ? null : passengers.get(c.passengerId).get("fullName"));
        }
        m.put("publicKeyX509", c.key);
        m.put("state", c.state);
        m.put("lockReason", c.lockReason);
        m.put("adminStatus", c.adminStatus);
        m.put("status", status(c));
        m.put("category", c.category);
        m.put("cardExpiry", c.cardExpiry);
        m.put("balance", c.balance);
        m.put("passType", c.passType);
        m.put("passRoute", c.passRoute);
        m.put("passExpiry", c.passExpiry);
        m.put("lastTxCounter", c.lastTxCounter);
        m.put("blacklisted", blacklist.containsKey(c.cardId));
        m.put("replacedBy", c.replacedBy);
        m.put("replaces", c.replaces);
        m.put("pendingTransfer", c.pendingTransfer);
        m.put("transferPass", c.transferPass);
        m.put("categoryPendingOnChip", c.categoryPendingOnChip);
        m.put("issuedAt", "2026-11-21T08:00:00");
        m.put("updatedAt", "2026-11-21T08:00:00");
        return m;
    }

    private CardRow register(String cardId, JsonNode in, Long passengerId, String category) {
        String key = in.path("publicKeyBase64").asText();
        if (cards.containsKey(cardId) || cards.values().stream().anyMatch(c -> c.key.equals(key))) {
            throw new HttpError(409, "Trùng mã thẻ hoặc khóa công khai");
        }
        CardRow c = new CardRow();
        c.cardId = cardId;
        c.key = key;
        c.passengerId = passengerId;
        c.category = category;
        c.cardExpiry = LocalDate.parse(in.path("cardExpiry").asText());
        cards.put(cardId, c);
        return c;
    }

    private Object cards(String role, String method, String[] p, Map<String, String> q, JsonNode in) {
        if (p.length == 1) {
            if (method.equals("POST")) {
                require(role, "ADMIN");
                long pid = in.path("passengerId").asLong();
                if (!passengers.containsKey(pid)
                        || !passengers.get(pid).get("category").equals(in.path("category").asText())) {
                    throw new HttpError(400, "Đối tượng không khớp hành khách");
                }
                return dto(register(in.path("cardId").asText(), in, pid, in.path("category").asText()), role);
            }
            require(role, "ADMIN");
            List<Object> items = cards.values().stream()
                    .filter(c -> c.cardId.contains(q.getOrDefault("q", "")))
                    .filter(c -> q.getOrDefault("status", status(c)).equals(status(c)))
                    .map(c -> (Object) dto(c, role)).toList();
            return Map.of("items", items, "total", items.size());
        }
        CardRow c = cards.get(p[1]);
        if (c == null) {
            throw new HttpError(404, "Thẻ không tồn tại");
        }
        if (p.length == 2) {
            return dto(c, role);
        }
        if (p[2].equals("challenge")) {
            byte[] challenge = new byte[16];
            new java.security.SecureRandom().nextBytes(challenge);
            String b64 = Base64.getEncoder().encodeToString(challenge);
            challenges.computeIfAbsent(c.cardId, k -> new ArrayList<>()).add(b64);
            return Map.of("challengeBase64", b64, "expiresAt", LocalDateTime.now().plusMinutes(2).withNano(0));
        }
        if (p[2].equals("holder-session") || p[2].equals("fraud-report")) {
            boolean holder = p[2].equals("holder-session");
            if (holder) {
                require(role, "ADMIN", "KIOSK");
            }
            String b64 = in.path("challengeBase64").asText();
            if (!challenges.getOrDefault(c.cardId, List.of()).remove(b64)) {
                throw new HttpError(409, "Thử thách không hợp lệ hoặc đã dùng");
            }
            byte[] challenge = Base64.getDecoder().decode(b64);
            byte[] sig = Base64.getDecoder().decode(in.path("signatureBase64").asText());
            java.security.PublicKey key = RsaKeys.fromBase64(c.key);
            // Được xác minh đúng với bộ đếm thẻ đã báo (docs/API.md), không bao giờ bằng cách dò tìm.
            long counter = in.path("txCounter").asLong(-1);
            boolean signed = counter >= 0
                    && com.buscard.common.BusCardClient.verifyAuth(key, sig, challenge, c.cardId, counter, holder);
            if (holder && !signed) {
                throw new HttpError(403, "Chữ ký thẻ không hợp lệ");
            }
            if (holder && counter < c.lastTxCounter) {
                throw new HttpError(409, "Thẻ quay lui: bộ đếm " + counter + " < " + c.lastTxCounter);
            }
            if (!holder && (!signed || counter >= c.lastTxCounter)) {
                throw new HttpError(422, "Không chứng minh được thẻ quay lui");
            }
            if (!holder) {
                fraudReports.add(c.cardId);
                block(c.cardId, "Máy quẹt báo thẻ quay lui: " + in.path("reason").asText(), "FRAUD");
                return dto(c, role);
            }
            String token = "h-" + c.cardId + "-" + ids++;
            holderSessions.put(token, c.cardId);
            return Map.of("token", token, "expiresAt", LocalDateTime.now().plusMinutes(10).withNano(0));
        }
        if (p[2].equals("passenger")) {
            require(role, "ADMIN");
            Map<String, Object> passenger = passengers.get(in.path("passengerId").asLong());
            if (passenger == null) {
                throw new HttpError(404, "Không có hành khách");
            }
            if (c.passengerId != null || !passenger.get("category").equals(c.category)
                    || c.adminStatus.equals("REVOKED") || c.adminStatus.equals("REPLACED")) {
                throw new HttpError(409, "Không gắn được hành khách");
            }
            c.passengerId = in.path("passengerId").asLong();
            return dto(c, role);
        }
        if (p[2].equals("sync")) {
            require(role, "ADMIN", "KIOSK");
            syncBodies.add(in);
            String reported = in.path("state").asText();
            if (c.state.equals("REVOKED") || reported.equals("PERSONALIZED")
                    && (c.state.equals("ACTIVE") || c.state.equals("LOCKED"))) {
                throw new HttpError(409, "Trạng thái chip không hợp lệ");
            }
            c.state = in.path("state").asText();
            c.lockReason = in.path("lockReason").asText();
            if (c.categoryPendingOnChip && c.category.equals(in.path("category").asText())) {
                c.categoryPendingOnChip = false;
            }
            if (role.equals("ADMIN") && !c.categoryPendingOnChip) {
                c.category = in.path("category").asText();
                c.cardExpiry = LocalDate.parse(in.path("cardExpiry").asText());
            }
            return dto(c, role);
        }
        require(role, "ADMIN");
        if (c.adminStatus.equals("REVOKED") || c.adminStatus.equals("REPLACED")) {
            throw new HttpError(409, "Thẻ đã thu hồi hoặc đã cấp lại");
        }
        String reason = in.path("reason").asText();
        switch (p[2]) {
            case "lock" -> c.adminStatus = "LOCKED";
            case "unlock" -> c.adminStatus = "NORMAL";
            case "report-lost" -> {
                c.adminStatus = "LOST";
                block(c.cardId, reason, "LOST");
            }
            case "cancel-lost" -> {
                c.adminStatus = "NORMAL";
                blacklist.remove(c.cardId);
            }
            case "revoke" -> {
                c.adminStatus = "REVOKED";
                block(c.cardId, reason, "REVOKED");
            }
            case "reissue" -> {
                if (c.passengerId == null) {
                    throw new HttpError(400, "Thẻ cũ chưa có hành khách");
                }
                if (blacklist.containsKey(c.cardId) && "FRAUD".equals(blacklist.get(c.cardId).get("source"))) {
                    throw new HttpError(409, "Thẻ bị đánh dấu gian lận");
                }
                CardRow n = register(in.path("newCardId").asText(), in, c.passengerId, c.category);
                n.replaces = c.cardId;
                // Những gì thẻ cũ còn nợ từ lần cấp lại của chính nó được chuyển tiếp; các phiếu TRANSFER của nó bị hủy.
                n.pendingTransfer = c.balance + c.pendingTransfer;
                c.pendingTransfer = 0;
                tickets.removeIf(k -> k.cardId().equals(c.cardId) && k.transfer());
                if (!c.passType.equals("NONE") && !LocalDate.parse(c.passExpiry).isBefore(LocalDate.now())) {
                    n.transferPass = new LinkedHashMap<>();
                    n.transferPass.put("passType", c.passType);
                    n.transferPass.put("passRoute", c.passRoute);
                    n.transferPass.put("passExpiry", c.passExpiry);
                }
                c.replacedBy = n.cardId;
                c.adminStatus = "REPLACED";
                block(c.cardId, reason, "REPLACED");
                return dto(n, role);
            }
            default -> throw new HttpError(404, p[2]);
        }
        return dto(c, role);
    }

    private static final List<String> SEVERITY = List.of("LOST", "MANUAL", "FRAUD", "REPLACED", "REVOKED");

    /** Mỗi thẻ một mục; nguồn nặng hơn thay nguồn nhẹ hơn, không bao giờ ngược lại. */
    public void block(String cardId, String reason, String source) {
        Map<String, Object> old = blacklist.get(cardId);
        if (old != null && SEVERITY.indexOf(old.get("source")) >= SEVERITY.indexOf(source)) {
            return;
        }
        blacklist.put(cardId, Map.of("cardId", cardId, "reason", reason, "source", source, "createdBy", "admin",
                "createdAt", "2026-11-21T08:00:00"));
    }

    private Object blacklist(String role, String method, String[] p, JsonNode in) {
        if (method.equals("GET")) {
            return new ArrayList<>(blacklist.values());
        }
        require(role, "ADMIN");
        if (method.equals("DELETE")) {
            CardRow c = cards.get(p[1]);
            if (c != null && List.of("LOST", "REVOKED", "REPLACED").contains(c.adminStatus)) {
                throw new HttpError(409, "Thẻ " + c.adminStatus + " phải nằm trong danh sách đen");
            }
            blacklist.remove(p[1]);
            return Map.of();
        }
        Map<String, Object> old = blacklist.get(in.path("cardId").asText());
        if (old != null && SEVERITY.indexOf(old.get("source")) >= SEVERITY.indexOf("MANUAL")) {
            throw new HttpError(409, "Thẻ đã có trong danh sách đen");
        }
        block(in.path("cardId").asText(), in.path("reason").asText(), "MANUAL");
        return blacklist.get(in.path("cardId").asText());
    }

    private Object transactions(String role, String method, String[] p, Map<String, String> q, JsonNode in) {
        if (method.equals("GET")) {
            require(role, p.length > 1 ? new String[] {"ADMIN", "KIOSK"} : new String[] {"ADMIN"});
            if (role.equals("KIOSK") && !holds(p[2])) {
                throw new HttpError(403, "Cần phiên chủ thẻ");
            }
            Predicate<TxRecord> mine = t -> p.length < 3 || t.cardId().equals(p[2]);
            List<Object> items = new ArrayList<>();
            accepted.values().stream().filter(mine).filter(t -> !"true".equals(q.get("anomaly"))
                    || anomalies.containsKey(t.cardId() + "#" + t.counter())).forEach(t -> items.add(txDto(t)));
            return p.length > 1 ? items : Map.of("items", items, "total", items.size());
        }
        TxRecord tx = TxRecord.fromRaw(Base64.getDecoder().decode(in.path("rawBase64").asText()),
                Base64.getDecoder().decode(in.path("signatureBase64").asText()));
        received.add(tx);
        CardRow c = cards.get(tx.cardId());
        if (c == null) {
            throw new HttpError(404, "Thẻ không tồn tại");
        }
        if (!tx.verify(RsaKeys.fromBase64(c.key))) {
            throw new HttpError(403, "Chữ ký sai");
        }
        TxRecord known = accepted.get(tx.cardId() + "#" + tx.counter());
        if (known != null) {
            if (!Arrays.equals(known.raw(), tx.raw())) {
                block(tx.cardId(), "Trùng bộ đếm", "FRAUD");
                throw new HttpError(409, "Trùng bộ đếm khác nội dung");
            }
            return txDto(known);
        }
        accepted.put(tx.cardId() + "#" + tx.counter(), tx);
        if (blacklist.containsKey(tx.cardId())) {
            flag(tx, "BLACKLISTED_CARD");
        }
        checkNeighbours(tx);
        if (tx.counter() > c.lastTxCounter) {
            c.lastTxCounter = tx.counter();
            c.balance = tx.balanceAfter();
        }
        switch (tx.type()) {
            case TOP_UP -> {
                Ticket used = tickets.stream().filter(k -> k.cardId().equals(tx.cardId())
                        && k.amount() == tx.amount() && k.time().equals(tx.time())).findFirst().orElse(null);
                if (used == null) {
                    flag(tx, "UNAUTHORIZED_TOP_UP");
                    block(tx.cardId(), "Nạp tiền không có phiếu", "FRAUD");
                } else {
                    tickets.remove(used);
                    if (used.transfer()) {
                        c.pendingTransfer = 0;
                        tickets.removeIf(k -> k.cardId().equals(tx.cardId()) && k.transfer());
                    }
                }
            }
            case BUY_PASS -> {
                PassTicket used = passTickets.stream().filter(k -> k.cardId().equals(tx.cardId())
                        && k.type() == tx.purchasedPassType() && k.route() == tx.route() && k.price() == tx.amount()
                        && k.time().equals(tx.time()) && k.expiry().toString().equals(in.path("passExpiry").asText()))
                        .findFirst().orElse(null);
                if (used == null) {
                    flag(tx, "UNAUTHORIZED_PASS");
                    block(tx.cardId(), "Vé tháng không có phiếu", "FRAUD");
                } else {
                    passTickets.remove(used);
                    c.passType = used.type().name();
                    c.passRoute = used.route();
                    c.passExpiry = used.expiry().toString();
                    if (used.transfer()) {
                        c.transferPass = null;
                    }
                }
            }
            case TAP_IN, TAP_OUT -> checkFare(c, tx);
            default -> { }
        }
        return txDto(tx);
    }

    private static long percent(String category) {
        return switch (category) {
            case "NORMAL" -> 100;
            case "STUDENT" -> 50;
            default -> 0;
        };
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> routeRow(int id) {
        return routes.stream().filter(r -> ((Number) r.get("routeId")).intValue() == id).findFirst().orElse(null);
    }

    private static long num(Map<String, Object> row, String key) {
        return ((Number) row.get(key)).longValue();
    }

    @SuppressWarnings("unchecked")
    private static int sequence(Map<String, Object> route, int stationId) {
        for (Map<String, Object> s : (List<Map<String, Object>>) route.get("stations")) {
            if (((Number) s.get("stationId")).intValue() == stationId) {
                return ((Number) s.get("sequenceOrder")).intValue();
            }
        }
        return -1;
    }

    /** FARE_MISMATCH (chỉ gắn cờ) cho chuyến trả tiền không có tiền phạt; PASS_NOT_FOUND cho chuyến miễn phí bằng vé tháng. */
    private void checkFare(CardRow c, TxRecord tx) {
        Map<String, Object> route = routeRow(tx.route());
        if (route == null || tx.penaltyApplied()) {
            return;
        }
        if (tx.passUsed()) {
            boolean covered = !c.passType.equals("NONE") && c.passExpiry != null
                    && !tx.time().toLocalDate().isAfter(LocalDate.parse(c.passExpiry))
                    && (c.passType.equals("INTERLINE") || c.passRoute == tx.route());
            String key = tx.cardId() + "#" + tx.counter();
            if (!covered && !anomalies.getOrDefault(key, "").contains("COUNTER_GAP")) {
                flag(tx, "PASS_NOT_FOUND");
                block(tx.cardId(), "Dùng vé tháng không có", "FRAUD");
            }
            return;
        }
        long pct = percent(c.category);
        Long expected = null;
        if (tx.type() == com.buscard.common.CardConstants.TxType.TAP_IN) {
            expected = "FLAT".equals(route.get("mode")) ? num(route, "baseFare") * pct / 100 : 0L;
        } else {
            TxRecord board = accepted.values().stream().filter(t -> t.cardId().equals(tx.cardId())
                    && t.counter() < tx.counter() && t.type() == com.buscard.common.CardConstants.TxType.TAP_IN)
                    .max(java.util.Comparator.comparingLong(TxRecord::counter)).orElse(null);
            int from = board == null || board.route() != tx.route() ? -1 : sequence(route, board.station());
            int to = sequence(route, tx.station());
            if (from > 0 && to > 0) {
                long raw = Math.min(num(route, "maxFare"),
                        num(route, "baseFare") + Math.abs(to - from) * num(route, "farePerStation"));
                expected = raw * pct / 100;
            }
        }
        if (expected != null && expected != tx.amount()) {
            flag(tx, "FARE_MISMATCH");
        }
    }

    private void flag(TxRecord tx, String code) {
        anomalies.merge(tx.cardId() + "#" + tx.counter(), code, (a, b) -> a.contains(b) ? a : a + "," + b);
    }

    private static boolean follows(long before, TxRecord t) {
        return before + (t.type() == com.buscard.common.CardConstants.TxType.TOP_UP ? t.amount() : -t.amount())
                == t.balanceAfter();
    }

    /** BALANCE_MISMATCH so với các bản ghi liền kề (gian lận), COUNTER_GAP cho đến khi bản ghi trước đến. */
    private void checkNeighbours(TxRecord tx) {
        TxRecord previous = accepted.get(tx.cardId() + "#" + (tx.counter() - 1));
        if (tx.counter() > 1 && previous == null) {
            flag(tx, "COUNTER_GAP");
        } else if (!follows(previous == null ? 0 : previous.balanceAfter(), tx)) {
            flag(tx, "BALANCE_MISMATCH");
            block(tx.cardId(), "Lệch số dư", "FRAUD");
        }
        TxRecord next = accepted.get(tx.cardId() + "#" + (tx.counter() + 1));
        if (next != null) {
            String key = next.cardId() + "#" + next.counter();
            String codes = anomalies.get(key);
            if (codes != null) {
                String rest = java.util.Arrays.stream(codes.split(",")).filter(x -> !x.equals("COUNTER_GAP"))
                        .collect(java.util.stream.Collectors.joining(","));
                if (rest.isEmpty()) {
                    anomalies.remove(key);
                } else {
                    anomalies.put(key, rest);
                }
            }
            if (!follows(tx.balanceAfter(), next)) {
                flag(next, "BALANCE_MISMATCH");
                block(tx.cardId(), "Lệch số dư", "FRAUD");
            }
        }
    }

    /** Mã bất thường theo "cardId#counter". */
    public final Map<String, String> anomalies = new HashMap<>();

    private Map<String, Object> txDto(TxRecord t) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", t.counter());
        m.put("cardId", t.cardId());
        m.put("txCounter", t.counter());
        m.put("txType", t.type().name());
        m.put("amount", t.amount());
        m.put("balanceAfter", t.balanceAfter());
        m.put("routeId", t.route());
        m.put("stationId", t.station());
        m.put("txTime", t.time() + ":00");
        m.put("flags", t.flags());
        m.put("verified", true);
        m.put("anomaly", anomalies.get(t.cardId() + "#" + t.counter()));
        m.put("recordedAt", t.time() + ":05");
        return m;
    }

    private Object routes(String role, String method, String[] p, JsonNode in) {
        if (method.equals("GET")) {
            return routes;
        }
        require(role, "ADMIN");
        int id = p.length > 1 ? Integer.parseInt(p[1]) : in.path("routeId").asInt();
        if (method.equals("DELETE")
                && accepted.values().stream().anyMatch(t -> t.route() == id)) {
            throw new HttpError(409, "Tuyến đã có giao dịch");
        }
        routes.removeIf(r -> r.get("routeId").equals(id));
        if (method.equals("DELETE")) {
            return Map.of();
        }
        @SuppressWarnings("unchecked")
        Map<String, Object> row = json.convertValue(in, Map.class);
        routes.add(row);
        return row;
    }

    private Object quote(Map<String, String> q) {
        long base = interlinePrice;
        if (q.get("type").equals("SINGLE_ROUTE")) {
            int id = Integer.parseInt(q.get("routeId"));
            base = ((Number) routes.stream().filter(r -> r.get("routeId").equals(id)).findFirst()
                    .orElseThrow(() -> new HttpError(404, "Không có tuyến")).get("monthlyPassPrice")).longValue();
        }
        long price = q.get("category").equals("NORMAL") ? base : base / 2;
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("type", q.get("type"));
        m.put("routeId", q.get("routeId") == null ? null : Integer.valueOf(q.get("routeId")));
        m.put("category", q.get("category"));
        m.put("price", price);
        return m;
    }

    private static void require(String role, String... allowed) {
        if (!List.of(allowed).contains(role)) {
            throw new HttpError(403, "Không đủ quyền");
        }
    }

    @Override
    public void close() {
        server.stop(0);
    }
}
