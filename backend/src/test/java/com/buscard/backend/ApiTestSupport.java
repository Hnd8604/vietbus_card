package com.buscard.backend;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request;

import com.buscard.common.CardCodec;
import com.buscard.common.CardConstants;
import com.buscard.common.CardConstants.Category;
import com.buscard.common.CardConstants.TxType;
import com.buscard.common.CardIds;
import com.buscard.common.RsaKeys;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.MissingNode;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;

/** Drives the API through the real security filter chain, with software RSA keys standing in for cards. */
@SpringBootTest
@AutoConfigureMockMvc
abstract class ApiTestSupport {

    protected static final String ADMIN = "admin";
    protected static final String KIOSK = "kiosk";
    protected static final String TERMINAL = "terminal";
    protected static final LocalDate EXPIRY = LocalDate.now().plusYears(3);
    /** Card clocks have minute precision. */
    protected static final LocalDateTime RECENT = LocalDateTime.now().minusHours(1).truncatedTo(ChronoUnit.MINUTES);
    protected static final LocalDateTime PASS_TIME = RECENT.plusMinutes(30);

    private static final AtomicInteger SEQ = new AtomicInteger();

    @Autowired
    protected MockMvc mvc;

    @Autowired
    protected ObjectMapper json;

    private final Map<String, String> tokens = new ConcurrentHashMap<>();

    /** Sent as {@code X-Card-Session} with every request while set. */
    protected String holderSession;

    protected record Reply(int status, JsonNode body) {
        Reply expect(int expected) {
            assertEquals(expected, status, () -> "body: " + body);
            if (expected >= 400) {
                assertEquals(true, body.path("error").isTextual(), "error body expected: " + body);
            }
            return this;
        }

        JsonNode at(String field) {
            return body.path(field);
        }

        String text(String field) {
            return body.path(field).isNull() ? null : body.path(field).asText();
        }

        long num(String field) {
            return body.path(field).asLong();
        }
    }

    /** A card with its own key pair; tracks nothing but identity. */
    protected record Card(String id, KeyPair keys, long passengerId) {
        String publicKey() {
            return RsaKeys.toBase64(keys.getPublic());
        }
    }

    // ------------------------------------------------------------------ HTTP

    protected Reply call(String user, HttpMethod method, String path, Object body) throws Exception {
        return callWithToken(user == null ? null : token(user), method, path, body);
    }

    protected Reply callWithToken(String token, HttpMethod method, String path, Object body) throws Exception {
        var req = request(method, path);
        if (token != null) {
            req.header("Authorization", "Bearer " + token);
        }
        if (holderSession != null) {
            req.header("X-Card-Session", holderSession);
        }
        if (body != null) {
            req.contentType(MediaType.APPLICATION_JSON)
                    .content(body instanceof String s ? s : json.writeValueAsString(body));
        }
        MockHttpServletResponse resp = mvc.perform(req).andReturn().getResponse();
        String text = resp.getContentAsString(StandardCharsets.UTF_8);
        return new Reply(resp.getStatus(), text.isEmpty() ? MissingNode.getInstance() : json.readTree(text));
    }

    protected Reply get(String user, String path) throws Exception {
        return call(user, HttpMethod.GET, path, null);
    }

    protected Reply post(String user, String path, Object body) throws Exception {
        return call(user, HttpMethod.POST, path, body);
    }

    protected Reply put(String user, String path, Object body) throws Exception {
        return call(user, HttpMethod.PUT, path, body);
    }

    protected Reply delete(String user, String path) throws Exception {
        return call(user, HttpMethod.DELETE, path, null);
    }

    protected Reply login(String username, String password) throws Exception {
        return post(null, "/api/auth/login", Map.of("username", username, "password", password));
    }

    protected String token(String user) throws Exception {
        String known = tokens.get(user);
        if (known == null) {
            known = login(user, user + "123").expect(200).text("token");
            tokens.put(user, known);
        }
        return known;
    }

    // ------------------------------------------------------------------ fixtures

    protected static String newCardId() {
        return "BCT" + String.format("%07d", SEQ.incrementAndGet());
    }

    protected static int newRouteId() {
        return 20_000 + SEQ.incrementAndGet();
    }

    protected Map<String, Object> passengerBody(String name, Category category) {
        Map<String, Object> m = new HashMap<>();
        m.put("fullName", name);
        m.put("dateOfBirth", "2001-05-20");
        m.put("phone", "0912345678");
        m.put("category", category == null ? null : category.name());
        return m;
    }

    protected long newPassenger(String name, Category category) throws Exception {
        return post(ADMIN, "/api/passengers", passengerBody(name, category)).expect(200).num("id");
    }

    protected Map<String, Object> cardBody(String cardId, String publicKey, Category category, Long passengerId) {
        Map<String, Object> m = new HashMap<>();
        m.put("cardId", cardId);
        m.put("publicKeyBase64", publicKey);
        m.put("category", category.name());
        m.put("cardExpiry", EXPIRY.toString());
        m.put("passengerId", passengerId);
        return m;
    }

    /** Registered, not yet activated. */
    protected Card newCard(Category category) throws Exception {
        long passenger = newPassenger("Nguyễn Văn A", category);
        Card card = new Card(newCardId(), RsaKeys.generate1024(), passenger);
        post(ADMIN, "/api/cards", cardBody(card.id(), card.publicKey(), category, passenger)).expect(200);
        return card;
    }

    protected Card activeCard(Category category) throws Exception {
        Card card = newCard(category);
        activate(card.id());
        return card;
    }

    protected Card activeCard() throws Exception {
        return activeCard(Category.NORMAL);
    }

    protected void activate(String cardId) throws Exception {
        sync(ADMIN, cardId, "ACTIVE").expect(200);
    }

    protected Reply sync(String user, String cardId, String state) throws Exception {
        return put(user, "/api/cards/" + cardId + "/sync", Map.of("state", state, "lockReason", "NONE"));
    }

    protected Reply card(String cardId) throws Exception {
        return get(ADMIN, "/api/cards/" + cardId).expect(200);
    }

    protected Reply action(String cardId, String action) throws Exception {
        return post(ADMIN, "/api/cards/" + cardId + "/" + action, Map.of("reason", "kiểm thử"));
    }

    // ------------------------------------------------------------------ signed records

    protected static byte[] raw(Card card, long counter, TxType type, long amount, long balanceAfter, int route,
                                int station, LocalDateTime time, int flags) {
        return CardCodec.concat(CardIds.toBytes(card.id()), CardCodec.amount(counter), new byte[] {(byte) type.code},
                CardCodec.amount(amount), CardCodec.amount(balanceAfter), CardCodec.u16(route), CardCodec.u16(station),
                CardCodec.dateTime(time), new byte[] {(byte) flags});
    }

    protected static Map<String, Object> signed(Card card, byte[] raw) {
        Map<String, Object> m = new HashMap<>();
        m.put("rawBase64", Base64.getEncoder().encodeToString(raw));
        m.put("signatureBase64", Base64.getEncoder().encodeToString(RsaKeys.sign(card.keys().getPrivate(), raw)));
        return m;
    }

    protected Reply tx(Card card, long counter, TxType type, long amount, long balanceAfter, int route, int station,
                       LocalDateTime time, int flags) throws Exception {
        return post(TERMINAL, "/api/transactions",
                signed(card, raw(card, counter, type, amount, balanceAfter, route, station, time, flags)));
    }

    /** What a kiosk does: have the issuer sign the top-up, run it on the card, post the record. */
    protected Reply topUp(Card card, long counter, long amount, long balanceAfter) throws Exception {
        authorizeTopUp(card, amount, RECENT);
        return postTopUp(card, counter, amount, balanceAfter);
    }

    /** Posts a TOP_UP record without asking the issuer for anything. */
    protected Reply postTopUp(Card card, long counter, long amount, long balanceAfter) throws Exception {
        return tx(card, counter, TxType.TOP_UP, amount, balanceAfter, 0, 0, RECENT, 0);
    }

    protected void authorizeTopUp(Card card, long amount, LocalDateTime time) throws Exception {
        sign(KIOSK, card.id(), CardConstants.INS_TOP_UP, topUpPayload(amount, time), null).expect(200);
    }

    protected Reply signTransfer(Card card, long amount) throws Exception {
        return sign(ADMIN, card.id(), CardConstants.INS_TOP_UP, topUpPayload(amount, RECENT), "TRANSFER");
    }

    /** What a kiosk does: the issuer signs the purchase (a free one as an admin transfer), then the record is posted. */
    protected Reply buyPass(Card card, long counter, int passType, int route, long price, long balanceAfter,
                            LocalDate expiry) throws Exception {
        signPass(price == 0 ? ADMIN : KIOSK, card, passType, route, expiry, price, PASS_TIME,
                price == 0 ? "TRANSFER" : null).expect(200);
        return postPass(card, counter, passType, route, price, balanceAfter, expiry);
    }

    protected static byte[] passPayload(int type, int route, LocalDate expiry, long price, LocalDateTime time) {
        return CardCodec.concat(new byte[] {(byte) type}, CardCodec.u16(route), CardCodec.date(expiry),
                CardCodec.amount(price), CardCodec.dateTime(time));
    }

    protected Reply signPass(String user, Card card, int type, int route, LocalDate expiry, long price,
                             LocalDateTime time, String purpose) throws Exception {
        return sign(user, card.id(), CardConstants.INS_BUY_PASS, passPayload(type, route, expiry, price, time), purpose);
    }

    /** Posts a BUY_PASS record without asking the issuer for anything. */
    protected Reply postPass(Card card, long counter, int passType, int route, long price, long balanceAfter,
                             LocalDate expiry) throws Exception {
        Map<String, Object> body = signed(card, raw(card, counter, TxType.BUY_PASS, price, balanceAfter, route, 0,
                PASS_TIME, passType));
        body.put("passType", passType == 2 ? "INTERLINE" : "SINGLE_ROUTE");
        body.put("passRoute", route);
        body.put("passExpiry", expiry == null ? null : expiry.toString());
        return post(KIOSK, "/api/transactions", body);
    }

    // ------------------------------------------------------------------ card proofs

    /** The card's INTERNAL_AUTH signature: P1=00 without the PIN, P1=01 (holder) after it. */
    protected static byte[] internalAuth(Card card, byte[] challenge, long counter, boolean holder) {
        return holder
                ? RsaKeys.sign(card.keys().getPrivate(), challenge, CardIds.toBytes(card.id()), CardCodec.amount(counter),
                        new byte[] {1})
                : RsaKeys.sign(card.keys().getPrivate(), challenge, CardIds.toBytes(card.id()), CardCodec.amount(counter));
    }

    protected byte[] challengeFor(String user, Card card) throws Exception {
        return Base64.getDecoder().decode(
                get(user, "/api/cards/" + card.id() + "/challenge").expect(200).text("challengeBase64"));
    }

    protected Reply proveHolder(String user, Card card, byte[] challenge, byte[] signature, long txCounter)
            throws Exception {
        return post(user, "/api/cards/" + card.id() + "/holder-session", Map.of(
                "challengeBase64", Base64.getEncoder().encodeToString(challenge),
                "signatureBase64", Base64.getEncoder().encodeToString(signature), "txCounter", txCounter));
    }

    /** The holder enters the PIN at the kiosk; the session is then sent with every request. */
    protected void asHolderOf(Card card, long counter) throws Exception {
        byte[] challenge = challengeFor(KIOSK, card);
        holderSession = proveHolder(KIOSK, card, challenge, internalAuth(card, challenge, counter, true), counter)
                .expect(200).text("token");
    }

    // ------------------------------------------------------------------ issuer & blacklist

    protected Reply sign(String user, String cardId, int ins, byte[] payload, String purpose) throws Exception {
        Map<String, Object> m = new HashMap<>();
        m.put("cardId", cardId);
        m.put("ins", ins);
        m.put("challengeBase64", Base64.getEncoder().encodeToString(new byte[CardConstants.CHALLENGE_LEN]));
        m.put("payloadBase64", Base64.getEncoder().encodeToString(payload));
        m.put("purpose", purpose);
        return post(user, "/api/issuer/sign", m);
    }

    protected static byte[] topUpPayload(long amount) {
        return topUpPayload(amount, RECENT);
    }

    protected static byte[] topUpPayload(long amount, LocalDateTime time) {
        return CardCodec.concat(CardCodec.amount(amount), CardCodec.dateTime(time));
    }

    protected Reply signTopUp(String user, String cardId, long amount) throws Exception {
        return sign(user, cardId, CardConstants.INS_TOP_UP, topUpPayload(amount), null);
    }

    protected JsonNode blacklistEntry(String cardId) throws Exception {
        for (JsonNode e : get(TERMINAL, "/api/blacklist").expect(200).body()) {
            if (e.path("cardId").asText().equals(cardId)) {
                return e;
            }
        }
        return null;
    }

    protected JsonNode audit(String action, String target) throws Exception {
        JsonNode items = get(ADMIN, "/api/audit-logs?action=" + action + "&q=" + target).expect(200).at("items");
        return items.isEmpty() ? null : items.get(0);
    }
}
