package com.buscard.backend;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.buscard.backend.service.FareService;
import com.buscard.backend.service.IssuerService;
import com.buscard.common.CardConstants;
import com.buscard.common.CardConstants.Category;
import com.buscard.common.CardConstants.PassType;
import com.buscard.common.CardConstants.RouteMode;
import com.buscard.common.CardConstants.TxType;
import com.buscard.common.CardIds;
import com.buscard.common.RsaKeys;
import com.buscard.common.TxRecord;
import java.time.LocalDateTime;
import java.util.Base64;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

class BusCardBackendApplicationTests extends ApiTestSupport {

    @Autowired
    private IssuerService issuerService;

    @Autowired
    private FareService fareService;

    @Test
    void issuerKeysInitializeAndSignValidChallenge() throws Exception {
        assertNotNull(issuerService.getPublicKey());
        assertNotNull(issuerService.getPublicKeyBase64());

        Card card = activeCard();
        byte[] challenge = new byte[16];
        byte[] payload = topUpPayload(50_000);
        Reply reply = sign(ADMIN, card.id(), CardConstants.INS_TOP_UP, payload, null).expect(200);
        byte[] sig = Base64.getDecoder().decode(reply.text("signatureBase64"));
        assertNotNull(sig);
        assertEquals(128, sig.length);

        boolean ok = RsaKeys.verify(issuerService.getPublicKey(), sig, challenge, CardIds.toBytes(card.id()),
                new byte[] {(byte) CardConstants.INS_TOP_UP}, payload);
        assertTrue(ok, "Issuer signature must verify with issuer public key");
        assertEquals(issuerService.getPublicKeyBase64(),
                get(KIOSK, "/api/issuer/public-key").expect(200).text("publicKeyBase64"));
    }

    @Test
    void fareCalculationAppliesDiscountsCorrectly() {
        // Route 1 is FLAT (7,000 VND)
        var normalQuote = fareService.quoteTrip(1, Category.NORMAL, null, null);
        assertEquals(7_000, normalQuote.fare());

        var studentQuote = fareService.quoteTrip(1, Category.STUDENT, null, null);
        assertEquals(3_500, studentQuote.fare());

        var elderlyQuote = fareService.quoteTrip(1, Category.ELDERLY, null, null);
        assertEquals(0, elderlyQuote.fare());

        // Route 86 is DISTANCE (Ga HN -> Long Bien: 2 stops => 5000 + 2*2500 = 10000)
        var distQuote = fareService.quoteTrip(86, Category.NORMAL, 8601, 8603);
        assertEquals(RouteMode.DISTANCE, distQuote.mode());
        assertEquals(10_000, distQuote.fare());

        // Monthly pass single route (Route 1: 140,000)
        assertEquals(140_000, fareService.quoteMonthlyPass(PassType.SINGLE_ROUTE, 1, Category.NORMAL));
        assertEquals(70_000, fareService.quoteMonthlyPass(PassType.SINGLE_ROUTE, 1, Category.STUDENT));
    }

    @Test
    void cardRegistrationAndTransactionSignatureVerification() throws Exception {
        Card card = newCard(Category.NORMAL);
        Reply registered = card(card.id());
        assertEquals("PERSONALIZED", registered.text("state"));
        assertEquals(0, registered.num("balance"));

        LocalDateTime time = LocalDateTime.of(2026, 11, 26, 10, 0);
        activate(card.id());
        authorizeTopUp(card, 50_000, time);
        byte[] raw = raw(card, 1, TxType.TOP_UP, 50_000, 50_000, 0, 0, time, 0);
        assertEquals(TxRecord.LENGTH, raw.length);

        Reply saved = post(KIOSK, "/api/transactions", signed(card, raw)).expect(200);
        assertTrue(saved.num("id") > 0);
        assertTrue(saved.at("verified").asBoolean());
        assertTrue(saved.at("anomaly").isNull());
        assertEquals(50_000, saved.num("balanceAfter"));
        assertEquals("2026-11-26T10:00:00", saved.text("txTime"));
        assertEquals(19, saved.text("recordedAt").length());

        Reply updated = card(card.id());
        assertEquals(50_000, updated.num("balance"));
        assertEquals(1, updated.num("lastTxCounter"));
    }
}
