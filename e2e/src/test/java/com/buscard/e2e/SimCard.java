package com.buscard.e2e;

import com.buscard.common.BusCardClient;
import com.buscard.common.CardInfo;
import com.buscard.desktop.AppContext;
import com.buscard.desktop.card.CardSlotManager;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.stream.Stream;

/**
 * One physical (simulated) card: a persistent JCardSim image with {@code BusCardApplet}, stored under its own slot
 * directory. Moving the card to a machine re-inserts it there, which starts a new card session (no PIN verified)
 * and clears that machine's open profile, exactly as pulling a real card out of one reader and into another.
 */
final class SimCard {

    private final Path cardsDir;
    private final String slot;
    private CardSlotManager reader;

    SimCard(Path cardsDir, String slot) {
        this.cardsDir = cardsDir;
        this.slot = slot;
    }

    /** Puts the card into the reader of {@code machine}; returns the APDU client of the new session. */
    BusCardClient insertInto(AppContext machine) {
        eject();
        reader = new CardSlotManager(cardsDir);
        reader.addListener(machine.workspace);
        reader.insertSavedSimulatedCard(slot);
        return reader.getClient();
    }

    BusCardClient client() {
        if (reader == null || reader.getClient() == null) {
            throw new IllegalStateException("card " + slot + " is not inserted");
        }
        return reader.getClient();
    }

    CardInfo info() {
        return client().getInfo();
    }

    void eject() {
        if (reader != null) {
            reader.eject();
            reader = null;
        }
    }

    /** Copies the stored chip image as it is now (a dump an attacker could restore later). */
    SimCard copyImageAs(String newSlot) {
        Path from = cardsDir.resolve(slot);
        Path to = cardsDir.resolve(newSlot);
        try (Stream<Path> files = Files.walk(from)) {
            for (Path p : (Iterable<Path>) files::iterator) {
                Path target = to.resolve(from.relativize(p).toString());
                if (Files.isDirectory(p)) {
                    Files.createDirectories(target);
                } else {
                    Files.copy(p, target);
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return new SimCard(cardsDir, newSlot);
    }
}
