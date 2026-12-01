package com.buscard.backend;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.buscard.backend.repo.IssuerKeyRepository;
import com.buscard.backend.security.KeyVault;
import com.buscard.common.CardCodec;
import com.buscard.common.CardConstants;
import com.buscard.common.CardConstants.CardState;
import com.fasterxml.jackson.databind.JsonNode;
import java.time.LocalDate;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

class BlacklistAndIssuerApiTest extends ApiTestSupport {

    private static final byte[] TO_ACTIVE = {(byte) CardState.ACTIVE.code};
    private static final byte[] TO_LOCKED = {(byte) CardState.LOCKED.code};
    private static final byte[] TO_REVOKED = {(byte) CardState.REVOKED.code};

    @Autowired
    private IssuerKeyRepository issuerKeys;

    private void ban(String cardId) throws Exception {
        post(ADMIN, "/api/blacklist", Map.of("cardId", cardId, "reason", "nghi gian lận")).expect(200);
    }

    @Test
    void addListAndRemove() throws Exception {
        Card c = activeCard();
        ban(c.id());
        JsonNode e = blacklistEntry(c.id());
        assertEquals("MANUAL", e.path("source").asText());
        assertEquals("nghi gian lận", e.path("reason").asText());
        assertEquals("admin", e.path("createdBy").asText());
        assertEquals(19, e.path("createdAt").asText().length());
        assertTrue(card(c.id()).at("blacklisted").asBoolean());
        assertEquals("ACTIVE", card(c.id()).text("status"), "blacklisting does not change the admin status");

        post(ADMIN, "/api/blacklist", Map.of("cardId", c.id(), "reason", "lại")).expect(409);
        post(ADMIN, "/api/blacklist", Map.of("cardId", "UNKNOWN", "reason", "x")).expect(404);
        post(ADMIN, "/api/blacklist", Map.of("cardId", c.id())).expect(400);
        delete(ADMIN, "/api/blacklist/" + c.id()).expect(204);
        assertNull(blacklistEntry(c.id()));
        delete(ADMIN, "/api/blacklist/" + c.id()).expect(404);
    }

    @Test
    void syncDoesNotLiftABan() throws Exception {
        Card c = activeCard();
        ban(c.id());
        sync(KIOSK, c.id(), "ACTIVE").expect(200);
        assertTrue(card(c.id()).at("blacklisted").asBoolean());
    }

    @Test
    void issuerKeyIsEncryptedAtRest() {
        var row = issuerKeys.findById("DEFAULT").orElseThrow();
        assertTrue(KeyVault.isSealed(row.getPrivateKeyPkcs8()));
    }

    @Test
    void topUpIsSignedOnlyForActiveNonBlacklistedCardsWithinLimits() throws Exception {
        Card c = newCard(CardConstants.Category.NORMAL);
        signTopUp(KIOSK, c.id(), 50_000).expect(409);
        activate(c.id());
        signTopUp(KIOSK, c.id(), 50_000).expect(200);
        signTopUp(ADMIN, c.id(), 50_000).expect(200);
        signTopUp(KIOSK, c.id(), 1_000).expect(200);
        signTopUp(KIOSK, c.id(), 5_000_000).expect(200);
        signTopUp(KIOSK, c.id(), 999).expect(400);
        signTopUp(KIOSK, c.id(), 5_000_001).expect(400);
        sign(KIOSK, c.id(), CardConstants.INS_TOP_UP, new byte[] {1, 2}, null).expect(400);
        signTopUp(KIOSK, "UNKNOWN", 50_000).expect(404);

        ban(c.id());
        signTopUp(ADMIN, c.id(), 50_000).expect(409);
        delete(ADMIN, "/api/blacklist/" + c.id()).expect(204);
        for (String[] step : new String[][] {{"lock", "unlock"}, {"report-lost", "cancel-lost"}}) {
            action(c.id(), step[0]).expect(200);
            signTopUp(KIOSK, c.id(), 50_000).expect(409);
            action(c.id(), step[1]).expect(200);
            signTopUp(KIOSK, c.id(), 50_000).expect(200);
        }
        put(ADMIN, "/api/cards/" + c.id() + "/sync", Map.of("state", "ACTIVE", "lockReason", "NONE",
                "cardExpiry", LocalDate.now().minusDays(1).toString())).expect(200);
        signTopUp(KIOSK, c.id(), 50_000).expect(409);
    }

    @Test
    void rolesAreLimitedToTheirCommands() throws Exception {
        Card c = activeCard();
        byte[] unblock = {6, '1', '2', '3', '4', '5', '6'};
        byte[] params = CardCodec.concat(new byte[] {0}, CardCodec.date(EXPIRY));
        Object[][] commands = {{CardConstants.INS_UNBLOCK_PIN, unblock}, {CardConstants.INS_SET_STATUS, TO_LOCKED},
                {CardConstants.INS_SET_STATUS, TO_ACTIVE}, {CardConstants.INS_SET_STATUS, TO_REVOKED},
                {CardConstants.INS_UPDATE_PARAMS, params}, {CardConstants.INS_ACTIVATE, new byte[0]}};
        for (Object[] cmd : commands) {
            sign(ADMIN, c.id(), (int) cmd[0], (byte[]) cmd[1], null).expect(200);
            sign(KIOSK, c.id(), (int) cmd[0], (byte[]) cmd[1], null).expect(403);
            sign(TERMINAL, c.id(), (int) cmd[0], (byte[]) cmd[1], null).expect(403);
        }
        sign(TERMINAL, c.id(), CardConstants.INS_TOP_UP, topUpPayload(10_000), null).expect(403);
        sign(ADMIN, c.id(), CardConstants.INS_GET_INFO, new byte[0], null).expect(400);
        sign(ADMIN, c.id(), CardConstants.INS_SET_STATUS, new byte[] {9}, null).expect(400);
        sign(ADMIN, c.id(), CardConstants.INS_ACTIVATE, new byte[0], "TRANSFER").expect(400);
        post(ADMIN, "/api/issuer/sign", Map.of("cardId", c.id(), "ins", CardConstants.INS_ACTIVATE,
                "challengeBase64", "AAAA")).expect(400);
    }

    @Test
    void terminalMayOnlyLockBlacklistedCards() throws Exception {
        Card c = activeCard();
        sign(TERMINAL, c.id(), CardConstants.INS_SET_STATUS, TO_LOCKED, null).expect(403);
        ban(c.id());
        sign(TERMINAL, c.id(), CardConstants.INS_SET_STATUS, TO_LOCKED, null).expect(200);
        sign(TERMINAL, c.id(), CardConstants.INS_SET_STATUS, TO_ACTIVE, null).expect(403);
        sign(TERMINAL, c.id(), CardConstants.INS_SET_STATUS, TO_REVOKED, null).expect(403);
    }

    @Test
    void finalCardsCannotBeRevivedOnChip() throws Exception {
        Card c = activeCard();
        action(c.id(), "revoke").expect(200);
        sign(ADMIN, c.id(), CardConstants.INS_SET_STATUS, TO_ACTIVE, null).expect(409);
        sign(ADMIN, c.id(), CardConstants.INS_UNBLOCK_PIN, new byte[] {4, '1', '2', '3', '4'}, null).expect(409);
        sign(ADMIN, c.id(), CardConstants.INS_SET_STATUS, TO_REVOKED, null).expect(200);
        sign(TERMINAL, c.id(), CardConstants.INS_SET_STATUS, TO_LOCKED, null).expect(200);
    }

    @Test
    void everySignatureAndRefusalIsJournaledWithoutThePin() throws Exception {
        Card c = activeCard();
        sign(ADMIN, c.id(), CardConstants.INS_UNBLOCK_PIN, new byte[] {6, '9', '8', '7', '6', '5', '4'}, null).expect(200);
        signTopUp(TERMINAL, c.id(), 70_000).expect(403);
        JsonNode items = get(ADMIN, "/api/audit-logs?action=ISSUER_SIGN&q=" + c.id()).expect(200).at("items");
        assertEquals(2, items.size());
        assertFalse(items.get(0).path("success").asBoolean());
        assertEquals("terminal", items.get(0).path("username").asText());
        assertTrue(items.get(1).path("success").asBoolean());
        assertEquals("UNBLOCK_PIN", items.get(1).path("detail").asText());
        assertFalse(items.toString().contains("987654"));
    }
}
