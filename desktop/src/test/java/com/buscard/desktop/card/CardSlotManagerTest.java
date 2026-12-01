package com.buscard.desktop.card;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.buscard.common.BusCardClient;
import com.buscard.common.CardConstants.Category;
import com.buscard.common.CardStatusException;
import com.buscard.desktop.support.DesktopTest;
import org.junit.jupiter.api.Test;

class CardSlotManagerTest extends DesktopTest {

    @Test
    void cardStateIsOnDiskWithoutEjecting() {
        BusCardClient card = issued("BC01", Category.NORMAL, 50_000);
        assertThrows(CardStatusException.class, () -> app.kiosk.verifyPin(card, "0000"));
        // A second manager over the same directory is what a restart after a crash looks like.
        CardSlotManager restarted = new CardSlotManager(dir);
        var info = restarted.insertSavedSimulatedCard("BC01");
        assertEquals(50_000, info.balance());
        assertEquals(1, info.txCounter());
        assertEquals(4, info.pinTriesRemaining());
        assertThrows(CardStatusException.class, () -> restarted.getClient().readProfile(), "session is not restored");
    }

    @Test
    void usesOnlyItsOwnDirectory() {
        assertTrue(app.slots.listAvailableSlots().stream().anyMatch(s -> s.slotId.equals("slot_1")));
        assertTrue(dir.resolve("slot_1").toFile().isDirectory());
    }
}
