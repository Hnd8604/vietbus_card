package com.buscard.desktop.service;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.buscard.common.BusCardClient;
import com.buscard.common.CardCodec;
import com.buscard.common.CardConstants.Category;
import com.buscard.desktop.support.DesktopTest;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class ApduLogMaskerTest extends DesktopTest {

    @Test
    void pinsAndPersonalDataNeverReachTheLog() {
        List<String> log = new ArrayList<>();
        app.slots.setApduLogger(log::add);
        BusCardClient card = issued("BC01", Category.NORMAL, 50_000, new byte[] {1, 2, 3, 4});
        app.kiosk.changePin(card, PIN, "13579246");
        app.admin.resetPin(card, "97531864");
        app.profiles.unlock(card, "97531864");

        String all = String.join("\n", log);
        for (String secret : new String[] {PIN, "13579246", "97531864", "Hành khách BC01", "0912345678"}) {
            assertFalse(all.contains(CardCodec.hex(secret.getBytes(StandardCharsets.UTF_8))), secret);
        }
        for (String command : new String[] {"VERIFY_PIN", "CHANGE_PIN", "UNBLOCK_PIN", "PERSONALIZE",
                "READ_PROFILE", "READ_PHOTO"}) {
            assertTrue(log.stream().anyMatch(l -> l.startsWith(command) && l.contains("[đã che]")), command);
        }
        assertTrue(log.stream().anyMatch(l -> l.startsWith("TOP_UP") && !l.contains("[đã che]")));
        assertTrue(log.stream().anyMatch(l -> l.startsWith("GET_INFO") && l.trim().endsWith("9000")));
    }
}
