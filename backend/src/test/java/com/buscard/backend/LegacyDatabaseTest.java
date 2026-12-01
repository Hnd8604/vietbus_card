package com.buscard.backend;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.buscard.backend.repo.CardRepository;
import com.buscard.backend.repo.IssuerKeyRepository;
import com.buscard.backend.security.KeyVault;
import com.buscard.backend.service.IssuerService;
import com.buscard.common.RsaKeys;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.Base64;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** Boots on a database created by the first release: plaintext issuer key, none of the new columns or tables. */
class LegacyDatabaseTest extends ApiTestSupport {

    private static final KeyPair ISSUER = RsaKeys.generate1024();

    @Autowired
    private IssuerKeyRepository issuerKeys;

    @Autowired
    private IssuerService issuerService;

    @Autowired
    private CardRepository cards;

    @DynamicPropertySource
    static void legacyDatabase(DynamicPropertyRegistry registry) throws Exception {
        String url = "jdbc:h2:mem:legacy;MODE=PostgreSQL;DB_CLOSE_DELAY=-1";
        String sql;
        try (var in = LegacyDatabaseTest.class.getResourceAsStream("/legacy-schema.sql")) {
            sql = new String(in.readAllBytes(), StandardCharsets.UTF_8)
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
                com.buscard.common.CardConstants.Category.NORMAL, null)).expect(409);
    }

    @Test
    void tripsAndTransactionsOfOldRecordsAreAvailable() throws Exception {
        Reply trips = get(ADMIN, "/api/trips?cardId=BC2026LEG001").expect(200);
        assertEquals(1, trips.num("total"));
        assertEquals("COMPLETED", trips.at("items").get(0).path("status").asText());
        assertEquals(10_000, trips.at("items").get(0).path("fare").asLong());
        assertEquals(3, get(ADMIN, "/api/transactions/card/BC2026LEG001").expect(200).body().size());
        assertEquals(50_000, get(ADMIN, "/api/reports/summary").expect(200).num("topUpTotal"));
    }
}
