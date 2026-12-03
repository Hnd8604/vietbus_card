package com.buscard.backend;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.buscard.backend.repo.CardChallengeRepository;
import com.buscard.backend.repo.HolderSessionRepository;
import com.buscard.backend.security.Hashes;
import com.buscard.common.CardCodec;
import com.buscard.common.CardConstants;
import com.buscard.common.CardConstants.Category;
import com.buscard.common.RsaKeys;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.Base64;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.support.TransactionTemplate;

/** Backend challenges, holder sessions (the PIN at the kiosk) and fraud reports from terminals. */
class CardProofApiTest extends ApiTestSupport {

    @Autowired
    private CardChallengeRepository challenges;

    @Autowired
    private HolderSessionRepository sessions;

    @Autowired
    private TransactionTemplate tx;

    // ------------------------------------------------------------------ challenges

    @Test
    void challengeIsSixteenFreshBytesForTwoMinutesForEveryRole() throws Exception {
        Card c = activeCard();
        for (String user : new String[] {ADMIN, KIOSK, TERMINAL}) {
            Reply r = get(user, "/api/cards/" + c.id() + "/challenge").expect(200);
            assertEquals(16, Base64.getDecoder().decode(r.text("challengeBase64")).length);
            LocalDateTime expires = LocalDateTime.parse(r.text("expiresAt").substring(0, 19));
            assertTrue(expires.isAfter(LocalDateTime.now().plusSeconds(90)), r.body().toString());
            assertTrue(expires.isBefore(LocalDateTime.now().plusSeconds(150)), r.body().toString());
        }
        assertFalse(java.util.Arrays.equals(challengeFor(KIOSK, c), challengeFor(KIOSK, c)));
        get(KIOSK, "/api/cards/UNKNOWN/challenge").expect(404);
        get(null, "/api/cards/" + c.id() + "/challenge").expect(401);
    }

    // ------------------------------------------------------------------ holder sessions

    @Test
    void kioskSeesAndEditsAPassengerOnlyWithTheHolderSessionOfTheirCard() throws Exception {
        Card c = activeCard(Category.STUDENT);
        topUp(c, 1, 50_000, 50_000).expect(200);
        String passenger = "/api/passengers/" + c.passengerId();
        get(KIOSK, passenger).expect(403);
        put(KIOSK, passenger, passengerBody("Tên Mới", Category.STUDENT)).expect(403);
        get(KIOSK, passenger + "/photo").expect(403);
        get(KIOSK, "/api/transactions/card/" + c.id()).expect(403);
        get(KIOSK, "/api/trips?cardId=" + c.id()).expect(403);
        Reply anonymous = get(KIOSK, "/api/cards/" + c.id()).expect(200);
        assertTrue(anonymous.at("passengerId").isNull());
        assertTrue(anonymous.at("passengerName").isNull());

        asHolderOf(c, 1);
        assertEquals("Nguyễn Văn A", get(KIOSK, passenger).expect(200).text("fullName"));
        assertEquals("Tên Mới", put(KIOSK, passenger, passengerBody("Tên Mới", Category.STUDENT)).expect(200)
                .text("fullName"));
        get(KIOSK, passenger + "/photo").expect(404); // allowed, just no photo yet
        assertEquals(1, get(KIOSK, "/api/transactions/card/" + c.id()).expect(200).body().size());
        get(KIOSK, "/api/trips?cardId=" + c.id()).expect(200);
        assertEquals("Tên Mới", get(KIOSK, "/api/cards/" + c.id()).expect(200).text("passengerName"));

        // the session covers that card and its passenger only
        Card other = activeCard();
        get(KIOSK, "/api/passengers/" + other.passengerId()).expect(403);
        get(KIOSK, "/api/transactions/card/" + other.id()).expect(403);
        assertTrue(get(KIOSK, "/api/cards/" + other.id()).at("passengerName").isNull());
        // lists stay closed to kiosks whatever the session
        get(KIOSK, "/api/passengers").expect(403);
        get(KIOSK, "/api/cards").expect(403);
        // a terminal holding the token gains nothing
        get(TERMINAL, passenger).expect(403);
        assertTrue(get(TERMINAL, "/api/cards/" + c.id()).at("passengerName").isNull());
        holderSession = null;
        get(KIOSK, passenger).expect(403);
        assertNotNull(audit("HOLDER_SESSION", c.id()));
    }

    @Test
    void holderSessionNeedsThePinSignatureOfThatCardOnAFreshChallenge() throws Exception {
        Card c = activeCard();
        topUp(c, 1, 50_000, 50_000).expect(200);

        byte[] ch = challengeFor(KIOSK, c);
        proveHolder(KIOSK, c, ch, internalAuth(c, ch, 1, false), 1).expect(422); // P1=00: no PIN was entered
        ch = challengeFor(KIOSK, c);
        Card impostor = new Card(c.id(), RsaKeys.generate1024(), 0);
        proveHolder(KIOSK, c, ch, internalAuth(impostor, ch, 1, true), 1).expect(422);
        // a rolled-back card (counter below what was reconciled), even with a valid PIN signature
        ch = challengeFor(KIOSK, c);
        proveHolder(KIOSK, c, ch, internalAuth(c, ch, 0, true), 0).expect(409);
        // the counter is verified exactly as reported, never searched for
        ch = challengeFor(KIOSK, c);
        proveHolder(KIOSK, c, ch, internalAuth(c, ch, 2, true), 1).expect(422);
        // a challenge the backend never gave out, or one for another card
        byte[] made = new byte[16];
        proveHolder(KIOSK, c, made, internalAuth(c, made, 1, true), 1).expect(422);
        Card other = activeCard();
        byte[] foreign = challengeFor(KIOSK, other);
        proveHolder(KIOSK, c, foreign, internalAuth(c, foreign, 1, true), 1).expect(422);

        // each challenge works once, even after a failed attempt
        ch = challengeFor(KIOSK, c);
        proveHolder(KIOSK, c, ch, new byte[128], 1).expect(422);
        proveHolder(KIOSK, c, ch, internalAuth(c, ch, 1, true), 1).expect(422);
        ch = challengeFor(KIOSK, c);
        proveHolder(KIOSK, c, ch, internalAuth(c, ch, 1, true), 1).expect(200);
        proveHolder(KIOSK, c, ch, internalAuth(c, ch, 1, true), 1).expect(422);
        // the card may be ahead of the backend after offline rides
        ch = challengeFor(KIOSK, c);
        proveHolder(KIOSK, c, ch, internalAuth(c, ch, 7, true), 7).expect(200);

        ch = challengeFor(TERMINAL, c);
        proveHolder(TERMINAL, c, ch, internalAuth(c, ch, 1, true), 1).expect(403);
        post(KIOSK, "/api/cards/" + c.id() + "/holder-session", Map.of("challengeBase64", "***",
                "signatureBase64", "AAAA", "txCounter", 1)).expect(400);
        post(KIOSK, "/api/cards/" + c.id() + "/holder-session", Map.of("challengeBase64", "AAAAAAAAAAAAAAAAAAAAAA==",
                "signatureBase64", "AAAA")).expect(400);
        post(KIOSK, "/api/cards/" + c.id() + "/holder-session", Map.of("challengeBase64", "AAAAAAAAAAAAAAAAAAAAAA==",
                "signatureBase64", "AAAA", "txCounter", -1)).expect(400);
        post(KIOSK, "/api/cards/" + c.id() + "/holder-session", Map.of()).expect(400);
    }

    @Test
    void expiredChallengeOrSessionIsRefused() throws Exception {
        Card c = activeCard();
        byte[] ch = challengeFor(KIOSK, c);
        tx.executeWithoutResult(s -> challenges.findById(CardCodec.hex(ch)).ifPresent(row -> {
            challenges.delete(row);
            challenges.flush();
            challenges.save(new com.buscard.backend.domain.CardChallengeEntity(CardCodec.hex(ch), c.id(),
                    Instant.now().minusSeconds(1)));
        }));
        proveHolder(KIOSK, c, ch, internalAuth(c, ch, 0, true), 0).expect(422);

        asHolderOf(c, 0);
        get(KIOSK, "/api/passengers/" + c.passengerId()).expect(200);
        String hash = Hashes.sha256Hex(holderSession);
        tx.executeWithoutResult(s -> {
            var row = sessions.findById(hash).orElseThrow();
            sessions.delete(row);
            sessions.flush();
            sessions.save(new com.buscard.backend.domain.HolderSessionEntity(hash, row.getCardId(),
                    row.getPassengerId(), row.getUsername(), row.getAuthTokenHash(), Instant.now().minusSeconds(1)));
        });
        get(KIOSK, "/api/passengers/" + c.passengerId()).expect(403);
        holderSession = "forged";
        get(KIOSK, "/api/passengers/" + c.passengerId()).expect(403);
    }

    @Test
    void adminNeedsNoHolderSession() throws Exception {
        Card c = activeCard();
        get(ADMIN, "/api/passengers/" + c.passengerId()).expect(200);
        get(ADMIN, "/api/passengers").expect(200);
        get(ADMIN, "/api/cards").expect(200);
        assertEquals("Nguyễn Văn A", get(ADMIN, "/api/cards/" + c.id()).text("passengerName"));
    }

    // ------------------------------------------------------------------ fraud reports

    private Reply report(String user, Card card, byte[] challenge, byte[] signature, long txCounter)
            throws Exception {
        return post(user, "/api/cards/" + card.id() + "/fraud-report", Map.of(
                "challengeBase64", Base64.getEncoder().encodeToString(challenge),
                "signatureBase64", Base64.getEncoder().encodeToString(signature), "txCounter", txCounter,
                "reason", "thẻ quay lui"));
    }

    @Test
    void rolledBackCardReportedByATerminalIsBlacklistedAndCanThenBeLocked() throws Exception {
        Card c = activeCard();
        topUp(c, 1, 50_000, 50_000).expect(200);
        tx(c, 2, com.buscard.common.CardConstants.TxType.TAP_IN, 7_000, 43_000, 1, 101, RECENT, 0).expect(200);
        sign(TERMINAL, c.id(), CardConstants.INS_SET_STATUS, new byte[] {4}, null).expect(403);

        byte[] ch = challengeFor(TERMINAL, c);
        Reply r = report(TERMINAL, c, ch, internalAuth(c, ch, 1, false), 1).expect(200);
        assertEquals(c.id(), r.text("cardId"));
        assertTrue(r.at("blacklisted").asBoolean());
        assertEquals("FRAUD", blacklistEntry(c.id()).path("source").asText());
        assertNotNull(audit("FRAUD_REPORT", c.id()));
        sign(TERMINAL, c.id(), CardConstants.INS_SET_STATUS, new byte[] {4}, null).expect(200);
    }

    @Test
    void unprovenFraudReportsChangeNothing() throws Exception {
        Card c = activeCard();
        topUp(c, 1, 50_000, 50_000).expect(200);
        tx(c, 2, com.buscard.common.CardConstants.TxType.TAP_IN, 7_000, 43_000, 1, 101, RECENT, 0).expect(200);
        long before = get(ADMIN, "/api/audit-logs?action=FRAUD_REPORT&q=" + c.id()).num("total");

        byte[] ch = challengeFor(TERMINAL, c);
        report(TERMINAL, c, ch, internalAuth(c, ch, 2, false), 2).expect(422);   // up to date
        ch = challengeFor(TERMINAL, c);
        report(TERMINAL, c, ch, internalAuth(c, ch, 5, false), 5).expect(422);   // ahead, offline rides
        ch = challengeFor(TERMINAL, c);
        Card impostor = new Card(c.id(), RsaKeys.generate1024(), 0);
        report(TERMINAL, c, ch, internalAuth(impostor, ch, 1, false), 1).expect(422);
        ch = challengeFor(TERMINAL, c);
        report(TERMINAL, c, ch, internalAuth(c, ch, 1, true), 1).expect(422);   // P1=01 is not what a terminal gets
        ch = challengeFor(TERMINAL, c);
        report(TERMINAL, c, ch, internalAuth(c, ch, 2, false), 1).expect(422);  // claims a lower counter than signed
        byte[] made = new byte[16];
        report(TERMINAL, c, made, internalAuth(c, made, 1, false), 1).expect(422);
        ch = challengeFor(TERMINAL, c);
        report(TERMINAL, c, ch, internalAuth(c, ch, 2, false), 2).expect(422);
        report(TERMINAL, c, ch, internalAuth(c, ch, 1, false), 1).expect(422);   // challenge already used

        assertNull(blacklistEntry(c.id()));
        assertFalse(card(c.id()).at("blacklisted").asBoolean());
        assertEquals(before + 8, get(ADMIN, "/api/audit-logs?action=FRAUD_REPORT&q=" + c.id()).num("total"));
        post(TERMINAL, "/api/cards/UNKNOWN/fraud-report", Map.of("challengeBase64", "AAAAAAAAAAAAAAAAAAAAAA==",
                "signatureBase64", "AAAA", "txCounter", 0, "reason", "x")).expect(422);
        post(TERMINAL, "/api/cards/" + c.id() + "/fraud-report", Map.of("challengeBase64", "AAAA",
                "signatureBase64", "AAAA")).expect(400);
    }

    // ------------------------------------------------------------------ kiosk catching the chip up

    @Test
    void kioskWritesOnlyAPendingCategoryChangeToTheChip() throws Exception {
        Card c = activeCard(Category.STUDENT);
        byte[] student = CardCodec.concat(new byte[] {(byte) Category.STUDENT.code}, CardCodec.date(EXPIRY));
        byte[] normal = CardCodec.concat(new byte[] {(byte) Category.NORMAL.code}, CardCodec.date(EXPIRY));
        sign(KIOSK, c.id(), CardConstants.INS_UPDATE_PARAMS, student, null).expect(403); // nothing pending
        put(ADMIN, "/api/passengers/" + c.passengerId(), passengerBody("Nguyễn Văn A", Category.NORMAL)).expect(200);
        assertTrue(card(c.id()).at("categoryPendingOnChip").asBoolean());

        sign(KIOSK, c.id(), CardConstants.INS_UPDATE_PARAMS, student, null).expect(403); // not the backend category
        sign(KIOSK, c.id(), CardConstants.INS_UPDATE_PARAMS, CardCodec.concat(new byte[] {0},
                CardCodec.date(EXPIRY.plusYears(5))), null).expect(403);                  // expiry changed
        sign(KIOSK, c.id(), CardConstants.INS_UPDATE_PARAMS, new byte[5], null).expect(403);
        sign(TERMINAL, c.id(), CardConstants.INS_UPDATE_PARAMS, normal, null).expect(403);
        sign(KIOSK, c.id(), CardConstants.INS_UPDATE_PARAMS, normal, null).expect(200);
        sign(ADMIN, c.id(), CardConstants.INS_UPDATE_PARAMS, student, null).expect(200);  // admins are not limited

        put(KIOSK, "/api/cards/" + c.id() + "/sync", Map.of("state", "ACTIVE", "lockReason", "NONE",
                "category", "NORMAL")).expect(200);
        assertFalse(card(c.id()).at("categoryPendingOnChip").asBoolean());
        sign(KIOSK, c.id(), CardConstants.INS_UPDATE_PARAMS, normal, null).expect(403);
    }

    // ------------------------------------------------------------------ other

    @Test
    void embeddedDatabaseOpensNoTcpPort() throws Exception {
        String props = Files.readString(Path.of("src/main/resources/application.properties"));
        assertFalse(props.contains("AUTO_SERVER=TRUE"), props);
    }
}
