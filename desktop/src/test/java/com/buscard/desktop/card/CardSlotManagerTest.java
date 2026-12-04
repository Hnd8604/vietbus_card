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
        // Trình quản lý thứ hai trên cùng thư mục chính là hình dạng của lần khởi động lại sau sự cố.
        CardSlotManager restarted = new CardSlotManager(dir);
        var info = restarted.insertSavedSimulatedCard("BC01");
        assertEquals(50_000, info.balance());
        assertEquals(1, info.txCounter());
        assertEquals(4, info.pinTriesRemaining());
        assertThrows(CardStatusException.class, () -> restarted.getClient().readProfile(), "session is not restored");
    }

    @Test
    void unreadableSavedCardIsReportedAndCanBeReset() throws Exception {
        issued("BC01", Category.NORMAL, 50_000);
        app.slots.eject();
        try (var files = java.nio.file.Files.walk(dir.resolve("BC01"))) {
            for (var f : files.filter(java.nio.file.Files::isRegularFile)
                    .filter(f -> f.getFileName().toString().matches("[0-9A-Fa-f]{10,}")).toList()) {
                java.nio.file.Files.write(f, new byte[] {1, 2, 3, 4, 5, 6, 7, 8}); // ví dụ bố cục applet cũ hơn
            }
        }
        CardSlotManager.UnreadableCardImageException e = assertThrows(
                CardSlotManager.UnreadableCardImageException.class, () -> app.slots.insertSavedSimulatedCard("BC01"));
        assertEquals("BC01", e.slotId());
        assertTrue(e.getMessage().contains("Reset"));
        assertEquals(false, app.slots.isCardInserted());
        app.slots.resetCardSlot("BC01");
        assertEquals(com.buscard.common.CardConstants.CardState.INSTALLED,
                app.slots.insertSavedSimulatedCard("BC01").state());
    }

    @Test
    void usesOnlyItsOwnDirectory() {
        assertTrue(app.slots.listAvailableSlots().stream().anyMatch(s -> s.slotId.equals("slot_1")));
        assertTrue(dir.resolve("slot_1").toFile().isDirectory());
    }
}
