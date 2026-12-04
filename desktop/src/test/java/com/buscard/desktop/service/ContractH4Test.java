package com.buscard.desktop.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.buscard.common.BusCardClient;
import com.buscard.common.CardConstants;
import com.buscard.common.CardConstants.CardState;
import com.buscard.common.CardConstants.Category;
import com.buscard.common.CardConstants.PassType;
import com.buscard.common.CardStatusException;
import com.buscard.common.IssuerAuthority;
import com.buscard.common.RsaKeys;
import com.buscard.desktop.net.BackendRejectedException;
import com.buscard.desktop.service.KioskService.PassPlan;
import com.buscard.desktop.service.TerminalService.TapResult;
import com.buscard.desktop.support.DesktopTest;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/** Các bổ sung hợp đồng sau lần kiểm định cuối (docs/API.md "Bổ sung sau kiểm định H4"). */
class ContractH4Test extends DesktopTest {

    // ------------------------------------------------------------------ mua vé tháng có chữ ký

    @Test
    void passCannotBeBoughtOffline() {
        BusCardClient card = issued("BC01", Category.NORMAL, 500_000);
        login("kiosk");
        PassPlan plan = app.kiosk.planPass(card, PassType.SINGLE_ROUTE, 32, TODAY);
        server.setDown(true);
        ServiceException e = assertThrows(ServiceException.class,
                () -> app.kiosk.planPass(card, PassType.SINGLE_ROUTE, 32, TODAY));
        assertTrue(e.getMessage().contains("Mua vé tháng cần kết nối Backend"), e.getMessage());
        assertThrows(RuntimeException.class, () -> app.kiosk.buyPass(card, plan, false, PIN, NOW));
        assertEquals(PassType.NONE, info().passType());
        assertEquals(500_000, info().balance());
    }

    @Test
    void passCannotBeBoughtWithoutAValidIssuerSignature() {
        BusCardClient card = issued("BC01", Category.NORMAL, 500_000);
        card.verifyPin(PIN);
        IssuerAuthority forged = IssuerAuthority.withKey(RsaKeys.generate1024().getPrivate());
        assertEquals(CardConstants.SW_ISSUER_AUTH_FAILED, assertThrows(CardStatusException.class,
                () -> card.buyPass(forged, PassType.INTERLINE, 0, TODAY.plusDays(30), 1_000, NOW)).sw());
        // Backend chỉ ký giá và hạn dùng của chính nó.
        assertEquals(409, assertThrows(BackendRejectedException.class, () -> card.buyPass(app.backend.issuer(),
                PassType.INTERLINE, 0, TODAY.plusDays(30), 1_000, NOW)).status());
        assertEquals(409, assertThrows(BackendRejectedException.class, () -> card.buyPass(app.backend.issuer(),
                PassType.INTERLINE, 0, TODAY.plusDays(90), 280_000, NOW)).status());
        assertEquals(PassType.NONE, info().passType());
        assertEquals(500_000, info().balance());
        PassPlan plan = app.kiosk.planPass(card, PassType.INTERLINE, null, TODAY);
        app.kiosk.buyPass(card, plan, false, PIN, NOW);
        assertEquals("INTERLINE", server.cards.get("BC01").passType);
        assertTrue(server.anomalies.isEmpty(), server.anomalies.toString());
    }

    // ------------------------------------------------------------------ phiên chủ thẻ

    @Test
    void kioskReadsPersonalDataOnlyInAHolderSessionOfThatCard() {
        issued("BC02", Category.NORMAL, 10_000);
        long pidB = server.cards.get("BC02").passengerId;
        BusCardClient a = issued("BC01", Category.STUDENT, 10_000);
        long pidA = server.cards.get("BC01").passengerId;
        login("kiosk");
        app.slots.refreshCardInfo();
        assertEquals(403, assertThrows(BackendRejectedException.class, () -> app.backend.passenger(pidA)).status());
        assertEquals(403, assertThrows(BackendRejectedException.class,
                () -> app.backend.cardTransactions("BC01")).status());
        assertNull(app.backend.card("BC01").passengerId(), "no passenger data without a session");
        assertEquals(403, assertThrows(BackendRejectedException.class,
                () -> app.backend.passengers("", 0, 10)).status(), "a KIOSK never lists passengers");
        assertEquals(403, assertThrows(BackendRejectedException.class,
                () -> app.backend.cards("", null, 0, 10)).status(), "nor cards");

        app.profiles.unlock(a, PIN); // PIN -> chuỗi thử thách -> INTERNAL_AUTH P1=01 -> phiên chủ thẻ
        assertTrue(app.backend.hasHolderSession("BC01"));
        assertEquals(pidA, app.backend.passenger(pidA).id());
        assertEquals(1, app.kiosk.history(a).transactions().size());
        assertEquals(pidA, app.backend.card("BC01").passengerId());
        assertEquals(403, assertThrows(BackendRejectedException.class, () -> app.backend.passenger(pidB)).status(),
                "scoped to its own card and passenger");
        assertEquals(403, assertThrows(BackendRejectedException.class,
                () -> app.backend.cardTransactions("BC02")).status());

        app.slots.eject();
        assertFalse(app.backend.hasHolderSession("BC01"), "ejecting ends the session");
        app.slots.insertSavedSimulatedCard("BC01");
        assertThrows(ServiceException.class, () -> app.kiosk.history(app.slots.getClient()));
        app.profiles.unlock(app.slots.getClient(), PIN);
        assertTrue(app.backend.hasHolderSession("BC01"));
        app.backend.logout();
        assertFalse(app.backend.hasHolderSession("BC01"), "logging out ends it too");
    }

    @Test
    void holderSessionNeedsThePinOnTheCard() {
        BusCardClient a = issued("BC01", Category.NORMAL, 10_000);
        login("kiosk");
        a.select(); // phiên thẻ mới: PIN chưa được xác minh
        assertEquals(CardConstants.SW_SECURITY_STATUS,
                assertThrows(CardStatusException.class, () -> a.attestPin(new byte[16])).sw());
        assertThrows(ServiceException.class, () -> app.kiosk.withHolder(a, "BC01", () -> null));
        assertFalse(app.backend.hasHolderSession("BC01"));
    }

    // ------------------------------------------------------------------ đối tượng bị admin thay đổi

    @Test
    void terminalPricesByTheBackendCategoryAndTheKioskUpdatesTheChip() {
        BusCardClient card = issued("BC01", Category.NORMAL, 100_000);
        long pid = server.cards.get("BC01").passengerId;
        var p = app.backend.passenger(pid);
        app.backend.updatePassenger(pid, p.fullName(), p.dateOfBirth(), p.phone(), Category.STUDENT);
        assertTrue(server.cards.get("BC01").categoryPendingOnChip);

        login("terminal");
        TapResult tap = app.terminal.tapIn(card, route(1), station(1, 0), NOW);
        assertTrue(tap.accepted(), tap.message());
        assertEquals(3_500, tap.charged(), "student price although the chip still says NORMAL");
        assertEquals(Category.NORMAL, info().category());

        login("kiosk");
        app.kiosk.planPass(card, PassType.INTERLINE, null, TODAY); // lần tiếp xúc máy bán vé kế tiếp
        assertEquals(Category.STUDENT, info().category(), "UPDATE_PARAMS written to the chip");
        assertFalse(server.cards.get("BC01").categoryPendingOnChip, "and reported with /sync");
        assertTrue(server.anomalies.isEmpty(), server.anomalies.toString());
    }

    // ------------------------------------------------------------------ báo cáo gian lận

    private void copySlot(String from, String to) throws Exception {
        app.slots.eject();
        Path src = dir.resolve(from);
        try (Stream<Path> walk = Files.walk(src)) {
            for (Path f : walk.toList()) {
                Path target = dir.resolve(to).resolve(src.relativize(f).toString());
                if (Files.isDirectory(f)) {
                    Files.createDirectories(target);
                } else {
                    Files.copy(f, target, StandardCopyOption.REPLACE_EXISTING);
                }
            }
        }
    }

    @Test
    void rolledBackCardIsReportedWithItsOwnSignatureThenLocked() throws Exception {
        issued("BC01", Category.NORMAL, 100_000);
        copySlot("BC01", "DUMP");
        login("terminal");
        app.slots.insertSavedSimulatedCard("BC01");
        assertTrue(app.terminal.tapIn(app.slots.getClient(), route(1), station(1, 0), NOW).accepted());

        app.slots.insertSavedSimulatedCard("DUMP");
        TapResult tap = app.terminal.tapIn(app.slots.getClient(), route(1), station(1, 0), NOW.plusMinutes(5));
        assertFalse(tap.accepted());
        assertTrue(tap.alert());
        assertEquals(java.util.List.of("BC01"), server.fraudReports);
        assertEquals("FRAUD", server.blacklist.get("BC01").get("source"));
        assertTrue(tap.notes().stream().anyMatch(n -> n.contains("Đã báo gian lận")), tap.notes().toString());
        assertEquals(CardState.LOCKED, info().state(), "the terminal locks the copy after the report");
    }

    @Test
    void holderSessionIsRefusedForARolledBackCard() throws Exception {
        issued("BC01", Category.NORMAL, 100_000);
        copySlot("BC01", "DUMP");
        app.slots.insertSavedSimulatedCard("BC01");
        assertTrue(app.terminal.tapIn(app.slots.getClient(), route(1), station(1, 0), NOW).accepted());
        login("kiosk");
        app.slots.insertSavedSimulatedCard("DUMP");
        BusCardClient dump = app.slots.getClient();
        dump.verifyPin(PIN);
        BackendRejectedException e = assertThrows(BackendRejectedException.class,
                () -> app.kiosk.withHolder(dump, "BC01", () -> null));
        assertEquals(409, e.status(), "counter 1 below the backend's 2");
        assertFalse(app.backend.hasHolderSession("BC01"));
    }

    @Test
    void fraudReportIsCheckedWithTheReportedCounter() {
        BusCardClient card = issued("BC01", Category.NORMAL, 100_000);
        long counter = card.getInfo().txCounter();
        byte[] challenge = app.backend.cardChallenge("BC01");
        byte[] signature = card.internalAuth(challenge);
        // Thẻ không tụt sau backend thì không chứng minh được gì.
        assertEquals(422, assertThrows(BackendRejectedException.class,
                () -> app.backend.fraudReport("BC01", challenge, signature, counter, "thử")).status());
        byte[] again = app.backend.cardChallenge("BC01");
        byte[] signed = card.internalAuth(again);
        // Khai bộ đếm khác với bộ đếm đã ký cũng thất bại.
        assertEquals(422, assertThrows(BackendRejectedException.class,
                () -> app.backend.fraudReport("BC01", again, signed, counter - 1, "thử")).status());
        assertFalse(server.blacklist.containsKey("BC01"));
    }

    @Test
    void newAnomalyCodesHaveLabels() {
        assertEquals("Vé tháng không được cấp phép, Sai giá vé, Không có vé tháng đã đối soát",
                Labels.anomaly("UNAUTHORIZED_PASS,FARE_MISMATCH,PASS_NOT_FOUND"));
    }
}
