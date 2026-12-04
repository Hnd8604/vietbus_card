package com.buscard.applet;

import static com.buscard.applet.CardFixture.CARD_EXPIRY;
import static com.buscard.applet.CardFixture.FLAT_ROUTE;
import static com.buscard.applet.CardFixture.ISSUER;
import static com.buscard.applet.CardFixture.NOW;
import static com.buscard.applet.CardFixture.PIN;
import static com.buscard.applet.CardFixture.TODAY;
import static com.buscard.applet.CardFixture.expectSw;
import static com.buscard.applet.CardFixture.hex;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.buscard.common.BusCardClient;
import com.buscard.common.CardCodec;
import com.buscard.common.CardConstants;
import com.buscard.common.CardConstants.PassType;
import com.buscard.common.CardIds;
import com.buscard.common.IssuerAuthority;
import com.buscard.common.RsaKeys;
import com.buscard.common.TxRecord;
import java.util.Arrays;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** BUY_PASS có chữ ký bên phát hành giống TOP_UP; INTERNAL_AUTH P1=01 chứng thực PIN đã xác minh trong phiên này. */
class BuyPassAndPinAttestationTest {

    private static final int BUY = CardConstants.INS_BUY_PASS;
    private static final int OK = CardConstants.SW_OK;
    private static final int AUTH_FAILED = CardConstants.SW_ISSUER_AUTH_FAILED;
    private static final int COND = CardConstants.SW_CONDITIONS;
    private static final int SECURITY = CardConstants.SW_SECURITY_STATUS;
    private static final long BALANCE = 300_000;
    private static final long PRICE = 200_000;

    private static byte[] payload() {
        return CardFixture.buyPassData(PassType.SINGLE_ROUTE.code, TODAY.plusDays(30), PRICE);
    }

    /** Thẻ đang hoạt động có số dư và một phiên PIN còn hiệu lực. */
    private static CardFixture card() {
        CardFixture f = CardFixture.activeWithBalance(BALANCE);
        f.client.verifyPin(PIN);
        return f;
    }

    private static void refused(CardFixture f, int sw, byte[] cmd) {
        byte[] before = f.snapshot();
        assertEquals(hex(sw), hex(f.sw(BUY, cmd)));
        assertArrayEquals(before, f.snapshot(), "a refused BUY_PASS changed the card");
        assertEquals(PassType.NONE, f.client.getInfo().passType());
    }

    // ------------------------------------------------------------------ BUY_PASS: luồng được chấp nhận

    @Test
    void aSignedPurchaseDebitsAndSetsThePass() {
        CardFixture f = card();
        assertEquals(OK, f.sw(BUY, f.signed(BUY, payload())));
        assertEquals(BALANCE - PRICE, f.client.getInfo().balance());
        assertEquals(PassType.SINGLE_ROUTE, f.client.getInfo().passType());
        TxRecord tx = f.client.getLastTx();
        assertEquals(CardConstants.TxType.BUY_PASS, tx.type());
        assertEquals(PassType.SINGLE_ROUTE, tx.purchasedPassType());
        assertTrue(tx.verify(f.cardKey));
    }

    @Test
    void theClientSignsThroughTheIssuerItIsGiven() {
        CardFixture f = card();
        String[] seen = new String[1];
        IssuerAuthority recording = (challenge, cardId, ins, data) -> {
            seen[0] = CardIds.toText(cardId) + "/" + Integer.toHexString(ins) + "/" + data.length;
            return ISSUER.sign(challenge, cardId, ins, data);
        };
        TxRecord tx = f.client.buyPass(recording, PassType.INTERLINE, 0, TODAY.plusDays(30), PRICE, NOW);
        assertEquals(f.cardId + "/43/17", seen[0]);
        assertEquals(PassType.INTERLINE, tx.purchasedPassType());
        assertArrayEquals(CardCodec.concat(new byte[] {2}, CardCodec.u16(0), CardCodec.date(TODAY.plusDays(30)),
                        CardCodec.amount(PRICE), CardCodec.dateTime(NOW)),
                BusCardClient.buyPassPayload(PassType.INTERLINE, 0, TODAY.plusDays(30), PRICE, NOW));
    }

    // ------------------------------------------------------------------ BUY_PASS: các lần từ chối

    @Test
    void withoutThePinAValidSignatureIsNotEnough() {
        CardFixture f = CardFixture.activeWithBalance(BALANCE); // kết thúc bằng chọn lại applet: không có phiên PIN
        refused(f, SECURITY, f.signed(BUY, payload()));
        expectSw(SECURITY, () -> f.client.buyPass(ISSUER, PassType.INTERLINE, 0, TODAY.plusDays(30), PRICE, NOW));
    }

    @Test
    void withoutAChallengeNothingIsAccepted() {
        CardFixture f = card();
        byte[] p = payload();
        refused(f, COND, CardCodec.concat(p, f.issuerSignature(new byte[16], BUY, p)));
        byte[] guessed = new byte[16];
        Arrays.fill(guessed, (byte) 0x77);
        refused(f, COND, CardCodec.concat(p, f.issuerSignature(guessed, BUY, p)));
    }

    @Test
    void aUsedChallengeCannotBuyTwice() {
        CardFixture f = card();
        byte[] cmd = f.signed(BUY, payload());
        assertEquals(OK, f.sw(BUY, cmd));
        byte[] before = f.snapshot();
        assertEquals(hex(COND), hex(f.sw(BUY, cmd)));
        assertArrayEquals(before, f.snapshot());
        assertEquals(BALANCE - PRICE, f.client.getInfo().balance());
    }

    @Test
    void aMissingSignatureIsAnIssuerFailureAndBurnsTheChallenge() {
        CardFixture f = card();
        byte[] p = payload();
        byte[] challenge = f.challenge();
        refused(f, AUTH_FAILED, p);
        refused(f, COND, CardCodec.concat(p, f.issuerSignature(challenge, BUY, p)));
    }

    @Test
    void aBadSignatureBurnsTheChallenge() {
        CardFixture f = card();
        byte[] good = f.signed(BUY, payload());
        byte[] bad = good.clone();
        bad[bad.length - 1] ^= 1;
        refused(f, AUTH_FAILED, bad);
        refused(f, COND, good);
    }

    @Test
    void everyTamperedPayloadByteIsDetected() {
        CardFixture f = card();
        for (int i = 0; i < 17; i++) {
            byte[] cmd = f.signed(BUY, payload());
            cmd[i] ^= 0x01;
            refused(f, AUTH_FAILED, cmd);
        }
    }

    @Test
    void aLowerPriceThanSignedIsRefused() {
        CardFixture f = card();
        byte[] signedFor = payload();
        byte[] sent = CardFixture.buyPassData(PassType.SINGLE_ROUTE.code, TODAY.plusDays(30), 1_000);
        refused(f, AUTH_FAILED, CardCodec.concat(sent, f.issuerSignature(f.challenge(), BUY, signedFor)));
    }

    @Test
    void aLongerExpiryThanSignedIsRefused() {
        CardFixture f = card();
        byte[] signedFor = payload();
        byte[] sent = CardFixture.buyPassData(PassType.SINGLE_ROUTE.code, TODAY.plusDays(365), PRICE);
        refused(f, AUTH_FAILED, CardCodec.concat(sent, f.issuerSignature(f.challenge(), BUY, signedFor)));
    }

    @Test
    void anotherPassTypeThanSignedIsRefused() {
        CardFixture f = card();
        byte[] signedFor = payload();
        byte[] sent = CardFixture.buyPassData(PassType.INTERLINE.code, TODAY.plusDays(30), PRICE);
        refused(f, AUTH_FAILED, CardCodec.concat(sent, f.issuerSignature(f.challenge(), BUY, signedFor)));
    }

    @Test
    void aSignatureForAnotherCardIsRefused() {
        CardFixture f = card();
        byte[] p = payload();
        byte[] sig = ISSUER.sign(f.challenge(), CardIds.toBytes("BC2026000002"), BUY, p);
        refused(f, AUTH_FAILED, CardCodec.concat(p, sig));
    }

    @Test
    void aPurchaseSignedForOneCardFailsOnAnother() {
        CardFixture a = CardFixture.activeWithBalance(BALANCE);
        CardFixture b = CardFixture.active("BC2026000002", CARD_EXPIRY);
        b.client.verifyPin(PIN);
        b.client.topUp(ISSUER, BALANCE, NOW);
        a.client.verifyPin(PIN);
        byte[] cmd = a.signed(BUY, payload());
        b.challenge();
        refused(b, AUTH_FAILED, cmd);
    }

    @Test
    void aSignatureByAnotherKeyIsRefused() {
        CardFixture f = card();
        byte[] p = payload();
        IssuerAuthority impostor = IssuerAuthority.withKey(RsaKeys.generate1024().getPrivate());
        byte[] sig = impostor.sign(f.challenge(), CardIds.toBytes(f.cardId), BUY, p);
        refused(f, AUTH_FAILED, CardCodec.concat(p, sig));
    }

    @Test
    void aTopUpSignatureCannotBuyAPass() {
        CardFixture f = card();
        byte[] p = payload();
        refused(f, AUTH_FAILED, CardCodec.concat(p, f.issuerSignature(f.challenge(), CardConstants.INS_TOP_UP, p)));
    }

    @Test
    void aPassSignatureCannotTopUp() {
        CardFixture f = card();
        byte[] p = CardFixture.topUpPayload(20_000);
        byte[] before = f.snapshot();
        byte[] cmd = CardCodec.concat(p, f.issuerSignature(f.challenge(), BUY, p));
        assertEquals(hex(AUTH_FAILED), hex(f.sw(CardConstants.INS_TOP_UP, cmd)));
        assertArrayEquals(before, f.snapshot());
    }

    @Test
    void aMissingTopUpSignatureIsAnIssuerFailureToo() {
        CardFixture f = card();
        f.challenge();
        byte[] before = f.snapshot();
        assertEquals(hex(AUTH_FAILED), hex(f.sw(CardConstants.INS_TOP_UP, CardFixture.topUpPayload(20_000))));
        assertArrayEquals(before, f.snapshot());
    }

    @Test
    void aSignedPayloadOfTheWrongLengthIsRefusedAndTheRightOneStillWorks() {
        CardFixture f = card();
        byte[] before = f.snapshot();
        for (int len : new int[] {0, 1, 16, 18, 30, 100}) {
            byte[] p = Arrays.copyOf(payload(), len);
            assertEquals("6700", hex(f.sw(BUY, f.signed(BUY, p))), "payload length " + len);
        }
        assertArrayEquals(before, f.snapshot());
        assertEquals(OK, f.sw(BUY, f.signed(BUY, payload())));
    }

    @Test
    void theChallengeDoesNotSurviveAReselect() {
        CardFixture f = card();
        byte[] cmd = f.signed(BUY, payload());
        f.client.select();
        f.client.verifyPin(PIN);
        refused(f, COND, cmd);
    }

    // ------------------------------------------------------------------ INTERNAL_AUTH P1=01

    private static byte[] challenge16() {
        byte[] c = new byte[16];
        Arrays.fill(c, (byte) 0x3C);
        return c;
    }

    @Test
    void pinAttestationNeedsThePin() {
        CardFixture f = CardFixture.active(); // kết thúc bằng chọn lại applet
        assertEquals(hex(SECURITY), hex(f.raw(0x80, CardConstants.INS_INTERNAL_AUTH, 1, 0, challenge16()).getSW()));
        assertEquals(0, f.raw(0x80, CardConstants.INS_INTERNAL_AUTH, 1, 0, challenge16()).getData().length);
        expectSw(SECURITY, () -> f.client.attestPin(challenge16()));
    }

    @Test
    void pinAttestationSignsTheMarkedMessage() {
        CardFixture f = CardFixture.activeWithBalance(10_000);
        f.client.verifyPin(PIN);
        long counter = f.client.getInfo().txCounter();
        byte[] c = challenge16();
        byte[] attested = f.client.attestPin(c);
        assertTrue(BusCardClient.verifyAuth(f.cardKey, attested, c, f.cardId, counter, true));
        assertFalse(BusCardClient.verifyAuth(f.cardKey, attested, c, f.cardId, counter, false));
        assertFalse(BusCardClient.verifyAuth(f.cardKey, attested, c, f.cardId, counter + 1, true));
        assertTrue(RsaKeys.verify(f.cardKey, attested, c, CardIds.toBytes(f.cardId), CardCodec.amount(counter),
                new byte[] {1}));

        byte[] plain = f.raw(CardConstants.INS_INTERNAL_AUTH, c).getData();
        assertTrue(BusCardClient.verifyAuth(f.cardKey, plain, c, f.cardId, counter, false));
        assertFalse(BusCardClient.verifyAuth(f.cardKey, plain, c, f.cardId, counter, true));
    }

    @Test
    void pinAttestationFollowsTheCounter() {
        CardFixture f = CardFixture.activeWithBalance(10_000);
        f.client.verifyPin(PIN);
        f.tapFlat(FLAT_ROUTE, 1_000, NOW);
        long counter = f.client.getInfo().txCounter();
        byte[] sig = f.client.attestPin(challenge16());
        assertTrue(BusCardClient.verifyAuth(f.cardKey, sig, challenge16(), f.cardId, counter, true));
        assertFalse(BusCardClient.verifyAuth(f.cardKey, sig, challenge16(), f.cardId, counter - 1, true));
    }

    @Test
    void theAttestationSessionEndsOnReselect() {
        CardFixture f = CardFixture.active();
        f.client.verifyPin(PIN);
        f.client.attestPin(challenge16());
        f.client.select();
        expectSw(SECURITY, () -> f.client.attestPin(challenge16()));
        f.sim.reset();
        f.client.select();
        expectSw(SECURITY, () -> f.client.attestPin(challenge16()));
    }

    @Test
    void aFailedPinAttemptEndsTheAttestation() {
        CardFixture f = CardFixture.active();
        f.client.verifyPin(PIN);
        expectSw(0x63C4, () -> f.client.verifyPin("0000"));
        expectSw(SECURITY, () -> f.client.attestPin(challenge16()));
    }

    @Test
    void anotherCardCannotAttestForThisOne() {
        CardFixture real = CardFixture.active();
        CardFixture other = CardFixture.active("BC2026000002", CARD_EXPIRY);
        other.client.verifyPin(PIN);
        byte[] sig = other.client.attestPin(challenge16());
        assertFalse(BusCardClient.verifyAuth(real.cardKey, sig, challenge16(), real.cardId, 0, true));
    }

    @ParameterizedTest
    @ValueSource(ints = {2, 3, 0x7F, 0x80, 0xFF})
    void otherP1ValuesAreRefused(int p1) {
        CardFixture f = CardFixture.active();
        f.client.verifyPin(PIN);
        assertEquals("6A86", hex(f.raw(0x80, CardConstants.INS_INTERNAL_AUTH, p1, 0, challenge16()).getSW()));
    }

    @Test
    void plainAuthenticationStillNeedsNoPin() {
        CardFixture f = CardFixture.active();
        assertTrue(f.client.authenticate(f.cardKey, f.client.getInfo()));
    }
}
