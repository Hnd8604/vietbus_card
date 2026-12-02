package com.buscard.desktop.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.buscard.common.ApduTransport;
import com.buscard.common.BusCardClient;
import com.buscard.common.CardConstants;
import com.buscard.common.CardConstants.Category;
import com.buscard.common.IssuerAuthority;
import com.buscard.desktop.card.CardSlotManager;
import com.buscard.desktop.service.TerminalService.TapResult;
import com.buscard.desktop.support.CardFaults;
import com.buscard.desktop.support.SpecSupport;
import com.licel.jcardsim.smartcardio.CardSimulator;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.KeyPair;
import java.security.interfaces.RSAPublicKey;
import java.util.Base64;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * Spec 7, 8: copied, rolled-back, forged and altered cards. A copy of a card image holds the genuine private key, so the
 * RSA challenge alone cannot tell it apart; the transaction counter signed in that challenge can.
 */
class SpecCloneAndRollbackTest extends SpecSupport {

    private void copySlot(String from, String to) {
        app.slots.eject();
        Path src = dir.resolve(from);
        Path dst = dir.resolve(to);
        try (Stream<Path> walk = Files.walk(src)) {
            for (Path p : walk.toList()) {
                Path target = dst.resolve(src.relativize(p).toString());
                if (Files.isDirectory(p)) {
                    Files.createDirectories(target);
                } else {
                    Files.copy(p, target, StandardCopyOption.REPLACE_EXISTING);
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private BusCardClient use(String slot) {
        app.slots.insertSavedSimulatedCard(slot);
        return app.slots.getClient();
    }

    @Test
    void copiedImageUsedInTheSameMinuteAtTheSameStopIsNotASecondFreeRide() {
        issued("BC01", Category.NORMAL, 100_000);
        copySlot("BC01", "COPY");
        assertTrue(in(use("BC01"), 1, 0, AT).accepted());
        TapResult copy = in(use("COPY"), 1, 0, AT);
        app.transactions.syncAll();
        assertTrue(!copy.accepted() || server.blacklist.containsKey("BC01"),
                "the copy rode on the same signed record as the original and nobody noticed");
    }

    @Test
    void copiedImageIsRefusedOnlineBecauseItsCounterIsBehindTheBackend() {
        issued("BC01", Category.NORMAL, 100_000);
        copySlot("BC01", "COPY");
        assertTrue(in(use("BC01"), 1, 0, AT).accepted());
        TapResult copy = in(use("COPY"), 1, 0, AT.plusMinutes(3));
        assertFalse(copy.accepted(), "chip counter 1 < backend counter 2: a rolled-back or copied card");
        assertTrue(copy.alert());
    }

    @Test
    void rolledBackBalanceIsRefusedOnline() {
        issued("BC01", Category.NORMAL, 100_000);
        copySlot("BC01", "SNAPSHOT");
        for (int i = 0; i < 3; i++) {
            assertTrue(in(use("BC01"), 1, 0, AT.plusMinutes(i)).accepted());
        }
        copySlot("SNAPSHOT", "BC01"); // the card is restored to its 100.000 state
        BusCardClient restored = use("BC01");
        assertEquals(100_000, restored.getInfo().balance());
        TapResult tap = in(restored, 1, 0, AT.plusMinutes(10));
        assertFalse(tap.accepted(), "a card whose counter went backwards must not ride");
    }

    @Test
    void bothCopiesUsedOfflineAreCaughtAtSyncAndNothingIsDropped() {
        issued("BC01", Category.NORMAL, 100_000);
        copySlot("BC01", "COPY");
        server.setDown(true);
        assertTrue(in(use("BC01"), 1, 0, AT).accepted());
        assertTrue(in(use("COPY"), 32, 0, AT.plusMinutes(4)).accepted(), "offline the copy cannot be told apart");
        assertEquals(2, app.queue.size(), "two different records with one counter are both kept");
        server.setDown(false);
        app.transactions.syncAll();
        assertEquals(0, app.queue.size());
        assertEquals(1, app.queue.rejected().size(), "the conflicting record stays visible");
        assertEquals(409, app.queue.rejected().get(0).status());
        assertEquals("FRAUD", server.blacklist.get("BC01").get("source"));
        CardSlotManager slots = app.slots;
        assertFalse(in(use("BC01"), 1, 0, AT.plusMinutes(9)).accepted());
        assertFalse(in(use("COPY"), 1, 0, AT.plusMinutes(9)).accepted());
        assertTrue(slots.getClient().getInfo().state() == CardConstants.CardState.LOCKED,
                "an online terminal locks a blacklisted chip");
    }

    /**
     * A shim between reader and card: the genuine card answers GET_INFO, the key and the challenge, a fake chip answers
     * TAP_IN with a record signed by its own key, so the genuine card is never charged.
     */
    @Test
    void tapRecordNotSignedByTheRegisteredCardIsNotAcceptedOnlineOrOffline() {
        BusCardClient genuine = issued("BC01", Category.NORMAL, 100_000);
        ApduTransport real = CardFaults.transportOf(genuine);
        CardSimulator fakeChip = new CardSimulator();
        fakeChip.installApplet(CardSlotManager.AID_BUSCARD, com.buscard.applet.BusCardApplet.class);
        BusCardClient fake = new BusCardClient(fakeChip::transmitCommand);
        fake.select();
        KeyPair fakeIssuer = com.buscard.common.RsaKeys.generate1024();
        fake.personalize("BC01", EXPIRY, Category.NORMAL, (RSAPublicKey) fakeIssuer.getPublic(), PIN);
        fake.activate(IssuerAuthority.withKey(fakeIssuer.getPrivate()));
        fake.verifyPin(PIN);
        fake.topUp(IssuerAuthority.withKey(fakeIssuer.getPrivate()), 100_000, AT);
        BusCardClient shim = CardFaults.routed(cmd -> cmd.getINS() == CardConstants.INS_TAP_IN
                ? (ApduTransport) fakeChip::transmitCommand : real);

        TapResult online = in(shim, 1, 0, AT);
        assertFalse(online.accepted(), "online: the record does not verify with the registered key");
        server.setDown(true);
        TapResult offline = in(shim, 1, 0, AT.plusMinutes(1));
        assertFalse(offline.accepted(), "offline: the terminal holds the registered key and can verify it");
        assertEquals(100_000, genuine.getInfo().balance());
    }

    @Test
    void alteredQueuedRecordIsRefusedByTheBackendAndKeptVisible() throws Exception {
        BusCardClient card = issued("BC01", Category.NORMAL, 100_000);
        server.setDown(true);
        assertTrue(in(card, 1, 0, AT).accepted());
        Path queue = dir.resolve("pending_tx_queue.json");
        String json = Files.readString(queue);
        String raw = app.queue.pending().get(0).rawBase64();
        byte[] bytes = Base64.getDecoder().decode(raw);
        bytes[24] = 0; // amount 7.000 -> 0 (low byte of the amount field)
        bytes[23] = 0;
        Files.writeString(queue, json.replace(raw, Base64.getEncoder().encodeToString(bytes)));
        server.setDown(false);
        app.transactions.syncAll();
        assertEquals(0, app.queue.size());
        assertEquals(1, app.queue.rejected().size());
        assertEquals(403, app.queue.rejected().get(0).status());
        assertFalse(server.accepted.containsKey("BC01#2"));
    }
}
