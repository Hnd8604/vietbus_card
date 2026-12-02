package com.buscard.desktop.service;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.buscard.common.BusCardClient;
import com.buscard.common.CardCodec;
import com.buscard.common.CardConstants.CardState;
import com.buscard.common.CardConstants.Category;
import com.buscard.common.CardConstants.PassType;
import com.buscard.common.CardStatusException;
import com.buscard.common.PassengerProfile;
import com.buscard.desktop.support.CardFaults;
import com.buscard.desktop.support.CardFaults.Faulty;
import com.buscard.desktop.support.SpecSupport;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Card removed in the middle of every service operation, PIN sessions bound to one card, PIN try counting (spec 2) and
 * PINs kept out of logs and local files.
 */
class SpecSessionSafetyTest extends SpecSupport {

    private static final byte[] PHOTO_OLD = photo(1, 500);
    private static final byte[] PHOTO_NEW = photo(7, 700);

    private static byte[] photo(int seed, int len) {
        byte[] b = new byte[len];
        for (int i = 0; i < len; i++) {
            b[i] = (byte) (seed * 31 + i);
        }
        return b;
    }

    /** Re-inserts the card and makes the "next online contact" a kiosk would make; returns the fresh client. */
    private BusCardClient reinsertAndContact(String slot) {
        app.slots.insertSavedSimulatedCard(slot);
        BusCardClient c = app.slots.getClient();
        app.transactions.syncAll();
        app.kiosk.planPass(c, PassType.INTERLINE, null, TODAY); // verifies the card online, recovers the last record
        return c;
    }

    /**
     * Runs {@code op} with the card lost at the 1st, 2nd, ... exchange, before or after the chip executed it, until the
     * operation completes without reaching the fault. After each attempt the money ledger must still balance.
     */
    private int everyExchange(String slot, boolean after, Consumer<BusCardClient> op) {
        int n = 1;
        for (; n < 80; n++) {
            Faulty f = CardFaults.losing(app.slots.getClient(), n, after);
            try {
                op.accept(f.client);
            } catch (RuntimeException expectedOrNot) {
                // the operator sees an error; what matters is the state that is left
            }
            BusCardClient c = reinsertAndContact(slot);
            assertLedger(slot, c.getInfo());
            if (!f.fired()) {
                return n;
            }
        }
        throw new AssertionError("operation never completed");
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void cardRemovedDuringTopUpNeverCreatesOrLosesMoney(boolean after) {
        issued("BC01", Category.NORMAL, 10_000);
        int steps = everyExchange("BC01", after, c -> app.kiosk.topUp(c, "1000", PIN, AT));
        assertTrue(steps > 3);
        // Every credit on the chip is backed by a signed ticket, and every ticket used at most once.
        assertTrue(server.anomalies.isEmpty(), server.anomalies.toString());
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void cardRemovedDuringPassPurchaseNeverCreatesOrLosesMoney(boolean after) {
        issued("BC01", Category.NORMAL, 3_000_000);
        everyExchange("BC01", after, c -> app.kiosk.buyPass(c, app.kiosk.planPass(c, PassType.SINGLE_ROUTE, 1,
                TODAY), true, PIN, AT));
        assertEquals(PassType.SINGLE_ROUTE, info().passType());
        assertEquals(PassType.SINGLE_ROUTE.name(), server.cards.get("BC01").passType,
                "the backend knows the pass the chip holds");
        assertEquals(String.valueOf(info().passExpiry()), server.cards.get("BC01").passExpiry);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void cardRemovedDuringTapsNeverCreatesOrLosesMoney(boolean after) {
        issued("BC01", Category.NORMAL, 1_000_000);
        login("terminal");
        everyExchange("BC01", after, c -> in(c, 1, 0, AT));
        everyExchange("BC01", after, c -> {
            if (!c.getInfo().onBoard()) {
                in(c, 86, 0, AT);
            }
            out(c, 86, 4, AT.plusMinutes(30));
        });
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void cardRemovedDuringPinChangeLeavesExactlyOneWorkingPin(boolean after) {
        issued("BC01", Category.NORMAL, 0);
        for (int n = 1; n <= 3; n++) {
            Faulty f = CardFaults.losing(app.slots.getClient(), n, after);
            String current = workingPin();
            String next = current.equals(PIN) ? "24680" : PIN;
            if (n == 3) {
                app.kiosk.changePin(f.client, current, next); // VERIFY_PIN and CHANGE_PIN: two exchanges
                assertFalse(f.fired());
                return;
            }
            assertThrows(RuntimeException.class, () -> app.kiosk.changePin(f.client, current, next),
                    "attempt " + n);
            app.slots.insertSavedSimulatedCard("BC01");
            String now = workingPin();
            assertTrue(now.equals(current) || now.equals(next));
            assertEquals(5, info().pinTriesRemaining(), "an interrupted change must not use up PIN tries");
        }
    }

    /** Which of the two PINs opens the card (consumes no try when right, resets tries). */
    private String workingPin() {
        BusCardClient c = app.slots.getClient();
        for (String p : new String[] {PIN, "24680"}) {
            try {
                c.verifyPin(p);
                c.select();
                return p;
            } catch (CardStatusException e) {
                // wrong one; the correct one below resets the counter
            }
        }
        throw new AssertionError("no PIN opens the card");
    }

    @Test
    void interruptedProfileSaveCanBeRepeatedAndThenTheCardHoldsTheNewData() {
        issued("BC01", Category.NORMAL, 0, PHOTO_OLD);
        PassengerProfile edited = new PassengerProfile("Tên Mới Sau Lỗi", TODAY.minusYears(30), "0987000111",
                Category.NORMAL);
        for (int n = 1; n < 60; n++) {
            app.profiles.unlock(app.slots.getClient(), PIN);
            app.workspace.choosePhoto(PHOTO_NEW);
            Faulty f = CardFaults.losing(app.slots.getClient(), n, true);
            try {
                app.profiles.save(f.client, edited);
            } catch (RuntimeException e) {
                assertTrue(f.fired(), "only the lost card may fail the save: " + e);
            }
            app.slots.insertSavedSimulatedCard("BC01");
            BusCardClient c = app.slots.getClient();
            if (!f.fired()) {
                c.verifyPin(PIN);
                assertEquals(edited, c.readProfile());
                assertArrayEquals(PHOTO_NEW, c.readPhoto(c.getInfo().photoLength()));
                return;
            }
        }
        throw new AssertionError("save never completed");
    }

    // ------------------------------------------------------------------ PIN session bound to the card

    @Test
    void unlockedSessionDoesNotFollowTheCardOutOfTheSlotNorToAnotherCard() {
        issued("BC02", Category.NORMAL, 0);
        BusCardClient a = issued("BC01", Category.NORMAL, 0, PHOTO_OLD);
        app.profiles.unlock(a, PIN);
        assertEquals(5, a.getInfo().pinTriesRemaining());
        app.kiosk.history(a);

        app.slots.eject();
        assertFalse(app.workspace.isOpen(), "removing the card closes the decrypted profile");
        assertThrows(RuntimeException.class, () -> app.kiosk.history(a), "the removed card's history is closed");
        app.slots.insertSavedSimulatedCard("BC02");
        BusCardClient b = app.slots.getClient();
        assertThrows(ServiceException.class, () -> app.kiosk.history(b));
        assertEquals(0x6982, assertThrows(CardStatusException.class, b::readProfile).sw());

        app.slots.insertSavedSimulatedCard("BC01");
        BusCardClient again = app.slots.getClient();
        assertFalse(app.workspace.isOpen());
        assertThrows(ServiceException.class, () -> app.kiosk.history(again), "re-inserting needs the PIN again");
        assertEquals(0x6982, assertThrows(CardStatusException.class, again::readProfile).sw());
    }

    // ------------------------------------------------------------------ PIN try counting

    @Test
    void wrongPinsAreCountedMalformedOnesAreNotAndARightOneResets() {
        BusCardClient card = issued("BC01", Category.NORMAL, 50_000);
        for (String bad : new String[] {"12", "abcd", "", "123456789", null}) {
            assertThrows(ServiceException.class, () -> app.kiosk.verifyPin(card, bad));
            assertThrows(ServiceException.class, () -> app.kiosk.topUp(card, "10000", bad, AT));
        }
        assertEquals(5, info().pinTriesRemaining());
        int signs = server.signRequests.size();
        for (int i = 4; i >= 1; i--) {
            CardStatusException e = assertThrows(CardStatusException.class,
                    () -> app.kiosk.topUp(card, "10000", "0000", AT));
            assertEquals(i, e.pinTriesRemaining());
        }
        assertEquals(signs, server.signRequests.size(), "nothing is signed for a wrong PIN");
        assertEquals(50_000, info().balance());
        app.kiosk.verifyPin(card, PIN);
        assertEquals(5, info().pinTriesRemaining());
    }

    @Test
    void fifthWrongPinThroughProfileRestoreIsKnownToTheBackend() {
        BusCardClient card = issued("BC01", Category.NORMAL, 0);
        for (int i = 0; i < 5; i++) {
            assertThrows(RuntimeException.class, () -> app.admin.restoreProfile(card, "0000"));
        }
        assertEquals(CardState.LOCKED, info().state());
        assertEquals("LOCKED", server.cards.get("BC01").state,
                "spec 1/2: the card is locked after 5 wrong PINs, the backend must show it");
    }

    @Test
    void pinLockWhileOfflineReachesTheBackendAtTheNextKioskContact() {
        BusCardClient card = issued("BC01", Category.NORMAL, 0);
        server.setDown(true);
        for (int i = 0; i < 5; i++) {
            assertThrows(CardStatusException.class, () -> app.kiosk.verifyPin(card, "0000"));
        }
        server.setDown(false);
        assertThrows(ServiceException.class, () -> app.kiosk.topUp(card, "10000", PIN, AT));
        assertEquals("LOCKED", server.cards.get("BC01").state);
        assertEquals("PIN", server.cards.get("BC01").lockReason);
    }

    // ------------------------------------------------------------------ PIN never in logs or on disk

    @Test
    void pinsNeverReachTheApduLogTheConsoleOrLocalFiles() throws Exception {
        String first = "73914682";
        String second = "46820173";
        String third = "59173468";
        List<String> log = new ArrayList<>();
        app.slots.setApduLogger(log::add);
        ByteArrayOutputStream console = new ByteArrayOutputStream();
        PrintStream out = System.out;
        PrintStream err = System.err;
        System.setOut(new PrintStream(console, true, StandardCharsets.UTF_8));
        System.setErr(new PrintStream(console, true, StandardCharsets.UTF_8));
        List<String> messages = new ArrayList<>();
        try {
            long p = server.addPassenger("Bí Mật", Category.NORMAL, PHOTO_OLD);
            BusCardClient card = blank("secret");
            app.admin.issue(card, "SEC1", EXPIRY, p, first);
            app.kiosk.topUp(card, "50000", first, AT);
            app.kiosk.changePin(card, first, second);
            for (String wrong : new String[] {first, third}) {
                messages.add(assertThrows(RuntimeException.class, () -> app.kiosk.verifyPin(card, wrong))
                        .getMessage());
            }
            app.admin.resetPin(card, third);
            app.profiles.unlock(card, third);
            server.setDown(true);
            in(card, 1, 0, AT); // queued offline
            app.slots.eject();
        } finally {
            System.setOut(out);
            System.setErr(err);
        }
        List<String> haystacks = new ArrayList<>(log);
        haystacks.add(console.toString(StandardCharsets.UTF_8));
        haystacks.addAll(messages);
        List<Path> files;
        try (Stream<Path> walk = Files.walk(dir)) {
            // The simulated chip's own EEPROM image is the card itself and is excluded.
            files = walk.filter(Files::isRegularFile)
                    .filter(f -> !f.getFileName().toString().matches("[0-9A-Fa-f]{10,}")).toList();
        }
        assertFalse(files.isEmpty());
        for (Path f : files) {
            haystacks.add(f + "\n" + new String(Files.readAllBytes(f), StandardCharsets.ISO_8859_1));
        }
        for (String pin : new String[] {first, second, third}) {
            String hex = CardCodec.hex(pin.getBytes(StandardCharsets.US_ASCII));
            for (String h : haystacks) {
                assertFalse(h.contains(pin) || h.toUpperCase().contains(hex),
                        "PIN " + pin + " leaked in: " + h.substring(0, Math.min(200, h.length())));
            }
        }
    }
}
