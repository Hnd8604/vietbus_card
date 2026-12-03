package com.buscard.backend;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.buscard.backend.repo.CardRepository;
import com.buscard.backend.repo.IssuerKeyRepository;
import com.buscard.backend.repo.SystemSettingRepository;
import com.buscard.backend.security.KeyVault;
import com.buscard.backend.service.IssuerService;
import com.buscard.backend.service.UpgradeMarkers;
import com.buscard.common.CardConstants;
import com.buscard.common.CardConstants.TxType;
import com.buscard.common.RsaKeys;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** Boots on a database created by the first release: plaintext issuer key, none of the new columns or tables. */
class LegacyDatabaseTest extends ApiTestSupport {

    private static final KeyPair ISSUER = RsaKeys.generate1024();
    private static final KeyPair CARD = RsaKeys.generate1024();
    private static final LocalDateTime BEFORE_UPGRADE = LocalDateTime.of(2024, 6, 1, 9, 0);

    @Autowired
    private IssuerKeyRepository issuerKeys;

    @Autowired
    private IssuerService issuerService;

    @Autowired
    private CardRepository cards;

    @Autowired
    private SystemSettingRepository settings;

    @Autowired
    private UpgradeMarkers markers;

    @DynamicPropertySource
    static void legacyDatabase(DynamicPropertyRegistry registry) throws Exception {
        String url = "jdbc:h2:mem:legacy;MODE=PostgreSQL;DB_CLOSE_DELAY=-1";
        String sql;
        try (var in = LegacyDatabaseTest.class.getResourceAsStream("/legacy-schema.sql")) {
            sql = new String(in.readAllBytes(), StandardCharsets.UTF_8)
                    .replace("@CARDKEY@", RsaKeys.toBase64(CARD.getPublic()))
                    .replace("@PRIVATE@", Base64.getEncoder().encodeToString(ISSUER.getPrivate().getEncoded()))
                    .replace("@PUBLIC@", RsaKeys.toBase64(ISSUER.getPublic()));
        }
        try (Connection c = DriverManager.getConnection(url, "sa", ""); Statement s = c.createStatement()) {
            s.execute(sql);
        }
        registry.add("spring.datasource.url", () -> url);
        registry.add("spring.jpa.hibernate.ddl-auto", () -> "update");
    }

    @Test
    void plaintextIssuerKeyIsEncryptedAndStillTheSameKey() {
        String stored = issuerKeys.findById("DEFAULT").orElseThrow().getPrivateKeyPkcs8();
        assertTrue(KeyVault.isSealed(stored));
        assertFalse(stored.contains(Base64.getEncoder().encodeToString(ISSUER.getPrivate().getEncoded()).substring(0, 40)));
        assertEquals(RsaKeys.toBase64(ISSUER.getPublic()), issuerService.getPublicKeyBase64());
    }

    @Test
    void oldCardsLoadWithDefaultsAndDuplicateKeysAreTolerated() throws Exception {
        Reply c = card("BC2026LEG001");
        assertEquals("NORMAL", c.text("adminStatus"));
        assertEquals(40_000, c.num("balance"));
        assertEquals(0, c.num("pendingTransfer"));
        assertTrue(c.at("passengerId").isNull());
        assertEquals(1, cards.findByPublicKeyHashIsNull().size(), "two old cards share one key; only one can claim it");
        assertEquals(200, sync(ADMIN, "BC2026LEG002", "ACTIVE").status());
        post(ADMIN, "/api/cards", cardBody("BC2026LEG003", c.text("publicKeyX509"),
                CardConstants.Category.NORMAL, null)).expect(409);
    }

    private Reply postTopUpAt(String cardId, long counter, long balanceAfter, LocalDateTime time) throws Exception {
        return tx(new Card(cardId, CARD, 0), counter, TxType.TOP_UP, 5_000, balanceAfter, 0, 0, time, 0).expect(200);
    }

    @Test
    void topUpsFromBeforeTheUpgradeNeedNoVoucherButLaterOnesDo() throws Exception {
        String id = "BC2026LEG002";
        sync(ADMIN, id, "ACTIVE").expect(200);
        // queued offline before the upgrade, delivered after it
        assertNull(postTopUpAt(id, 1, 5_000, BEFORE_UPGRADE).text("anomaly"));
        assertNull(blacklistEntry(id));

        // a signature given out now is tracked even if its payload is back-dated: it works once
        LocalDateTime backdated = BEFORE_UPGRADE.plusDays(1);
        sign(KIOSK, id, CardConstants.INS_TOP_UP, topUpPayload(5_000, backdated), null).expect(200);
        assertNull(postTopUpAt(id, 2, 10_000, backdated).text("anomaly"));
        assertEquals("UNAUTHORIZED_TOP_UP", postTopUpAt(id, 3, 15_000, backdated).text("anomaly"));
        assertEquals("FRAUD", blacklistEntry(id).path("source").asText());
        delete(ADMIN, "/api/blacklist/" + id).expect(204);

        // dated after the upgrade
        assertEquals("UNAUTHORIZED_TOP_UP", postTopUpAt(id, 4, 20_000, LocalDateTime.now()).text("anomaly"));
        assertEquals("FRAUD", blacklistEntry(id).path("source").asText());
    }

    @Test
    void upgradeTimeIsRememberedAcrossRestarts() {
        String recorded = settings.findById("top_up_vouchers_since").orElseThrow().getValue();
        markers.afterSingletonsInstantiated();
        assertEquals(recorded, settings.findById("top_up_vouchers_since").orElseThrow().getValue());
    }

    @Test
    void tripsAndTransactionsOfOldRecordsAreAvailable() throws Exception {
        Reply trips = get(ADMIN, "/api/trips?cardId=BC2026LEG001").expect(200);
        assertEquals(1, trips.num("total"));
        assertEquals("COMPLETED", trips.at("items").get(0).path("status").asText());
        assertEquals(10_000, trips.at("items").get(0).path("fare").asLong());
        assertEquals(3, get(ADMIN, "/api/transactions/card/BC2026LEG001").expect(200).body().size());
        assertEquals(50_000, get(ADMIN, "/api/reports/summary?from=2026-11-26&to=2026-11-26").expect(200).num("topUpTotal"));
    }

    /** Q6: a route from before route versions existed keeps its configuration as the version in force until then. */
    @Test
    void routeFromBeforeTheHistoryKeepsItsOldFareAfterAChange() throws Exception {
        Card c = activeCard();
        topUp(c, 1, 100_000, 100_000).expect(200);
        LocalDateTime t = LocalDateTime.now().minusHours(1).truncatedTo(ChronoUnit.MINUTES);
        assertNull(tx(c, 2, TxType.TAP_IN, 8_000, 92_000, 32, 3201, t, 0).expect(200).text("anomaly"));

        Map<String, Object> r32 = new HashMap<>(Map.of("routeId", 32, "code", "32", "name", "Tuyến 32",
                "mode", "FLAT", "baseFare", 9_000, "farePerStation", 0, "maxFare", 9_000, "monthlyPassPrice", 160_000));
        List<Map<String, Object>> stations = new ArrayList<>();
        for (int i = 1; i <= 5; i++) {
            stations.add(Map.of("stationId", 3200 + i, "sequenceOrder", i, "name", "Trạm " + i));
        }
        r32.put("stations", stations);
        put(ADMIN, "/api/routes/32", r32).expect(200);

        // a terminal still on the old table, and one with the new table
        assertNull(tx(c, 3, TxType.TAP_IN, 8_000, 84_000, 32, 3202, t.plusMinutes(5), 0).expect(200).text("anomaly"));
        assertNull(tx(c, 4, TxType.TAP_IN, 9_000, 75_000, 32, 3203, t.plusMinutes(6), 0).expect(200).text("anomaly"));
        assertNull(blacklistEntry(c.id()));
        assertEquals("UNKNOWN_STOP", tx(c, 5, TxType.TAP_IN, 9_000, 66_000, 32, 9999, t.plusMinutes(7), 0)
                .expect(200).text("anomaly"));
        assertEquals("FRAUD", blacklistEntry(c.id()).path("source").asText());
    }
}
