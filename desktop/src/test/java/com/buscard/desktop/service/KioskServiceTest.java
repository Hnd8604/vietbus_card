package com.buscard.desktop.service;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.buscard.common.BusCardClient;
import com.buscard.common.CardConstants.CardState;
import com.buscard.common.CardConstants.Category;
import com.buscard.common.CardConstants.PassType;
import com.buscard.common.CardStatusException;
import com.buscard.common.PassengerProfile;
import com.buscard.desktop.service.KioskService.PassPlan;
import com.buscard.desktop.service.KioskService.WalletResult;
import com.buscard.desktop.service.TransactionService.Status;
import com.buscard.desktop.support.DesktopTest;
import org.junit.jupiter.api.Test;

class KioskServiceTest extends DesktopTest {

    private static final byte[] PHOTO_A = {1, 2, 3, 4, 5};
    private static final byte[] PHOTO_B = {9, 8, 7};

    @Test
    void topUpIsSignedRecordedAndReportedLow() {
        BusCardClient card = issued("BC01", Category.NORMAL, 0);
        login("kiosk");
        WalletResult low = app.kiosk.topUp(card, "10.000", PIN, NOW);
        assertTrue(low.lowBalance());
        assertTrue(KioskService.isLow(info()));
        WalletResult ok = app.kiosk.topUp(card, "50000", PIN, NOW);
        assertEquals(60_000, ok.tx().balanceAfter());
        assertEquals(Status.ACCEPTED, ok.outcome().status());
        assertFalse(ok.lowBalance());
        assertFalse(KioskService.isLow(info()));
        assertEquals(60_000, server.cards.get("BC01").balance);
    }

    @Test
    void badNumbersAreMessagesNotCrashes() {
        BusCardClient card = issued("BC01", Category.NORMAL, 0);
        for (String text : new String[] {"abc", "", null, "-5000", "1e6", "999", "5000001", "99999999999999999999",
                "10.00"}) {
            assertThrows(ServiceException.class, () -> app.kiosk.topUp(card, text, PIN, NOW), String.valueOf(text));
        }
        for (String text : new String[] {"abc", "", null, "0", "-1", "21", "1.5", "99999999999"}) {
            assertThrows(ServiceException.class, () -> Inputs.years(text), String.valueOf(text));
            assertThrows(ServiceException.class, () -> app.admin.renew(card, text), String.valueOf(text));
        }
        assertEquals(5, Inputs.years(" 5 "));
        assertEquals(0, info().balance());
        assertEquals(5, info().pinTriesRemaining());
    }

    @Test
    void rejectedTopUpTellsThatTheChipChanged() {
        BusCardClient card = issued("BC01", Category.NORMAL, 0);
        server.failNext("POST /api/transactions", 403);
        WalletResult r = app.kiosk.topUp(card, "50000", PIN, NOW);
        assertEquals(Status.REJECTED, r.outcome().status());
        assertTrue(r.outcome().message().contains("Thẻ ĐÃ ghi nhận giao dịch trên chip (số dư 50.000 đ)"));
        assertEquals(50_000, info().balance());
        assertEquals(1, app.queue.rejected().size());
    }

    @Test
    void everyTopUpAttemptIsSignedForItsOwnTimeAndTheRecordMatchesThatTicket() {
        BusCardClient card = issued("BC01", Category.NORMAL, 0);
        server.failNext("POST /api/issuer/sign", 500);
        assertThrows(com.buscard.desktop.net.BackendException.class,
                () -> app.kiosk.topUp(card, "50000", PIN, NOW.minusMinutes(5)));
        server.signRequests.clear();
        app.kiosk.topUp(card, "20000", PIN, NOW.minusMinutes(2));
        WalletResult second = app.kiosk.topUp(card, "20000", PIN, NOW);
        assertEquals(2, server.signRequests.size());
        assertFalse(server.signRequests.get(0).path("payloadBase64").equals(
                server.signRequests.get(1).path("payloadBase64")), "payload of the earlier attempt is not reused");
        assertEquals(NOW, second.tx().time());
        assertTrue(server.tickets.isEmpty());
        assertTrue(server.anomalies.isEmpty());
        assertEquals(Status.ACCEPTED, second.outcome().status());
    }

    @Test
    void queuedTopUpIsResentUnchangedAndStillMatchesItsTicket() {
        BusCardClient card = issued("BC01", Category.NORMAL, 0);
        server.failNext("POST /api/transactions", 503);
        WalletResult r = app.kiosk.topUp(card, "50000", PIN, NOW.minusMinutes(3));
        assertEquals(Status.QUEUED, r.outcome().status());
        assertEquals(1, app.transactions.syncAll().accepted());
        assertEquals(NOW.minusMinutes(3), server.accepted.get("BC01#1").time());
        assertTrue(server.anomalies.isEmpty());
        assertTrue(server.tickets.isEmpty());
    }

    /** Câu trả lời cho TOP_UP bị mất: trước hoặc sau khi chip thực hiện nó. */
    private BusCardClient losingTopUpAnswer(BusCardClient card, boolean executed) {
        var real = com.buscard.desktop.support.CardFaults.transportOf(card);
        return new BusCardClient(cmd -> {
            if (cmd.getINS() == com.buscard.common.CardConstants.INS_TOP_UP) {
                if (executed) {
                    real.transmit(cmd);
                }
                throw new IllegalStateException("Thẻ đã rời đầu đọc");
            }
            return real.transmit(cmd);
        });
    }

    @Test
    void retryAfterAnUnknownTopUpResultIsStoppedWhenTheChipWasCredited() {
        BusCardClient card = issued("BC01", Category.NORMAL, 0);
        ServiceException unknown = assertThrows(ServiceException.class,
                () -> app.kiosk.topUp(losingTopUpAnswer(card, true), "50000", PIN, NOW));
        assertTrue(unknown.getMessage().contains("Không rõ"), unknown.getMessage());
        ServiceException warned = assertThrows(ServiceException.class,
                () -> app.kiosk.topUp(card, "50000", PIN, NOW.plusMinutes(1)));
        assertTrue(warned.getMessage().contains("ĐÃ ghi nhận"), warned.getMessage());
        assertEquals(50_000, info().balance(), "credited once");
        assertTrue(server.accepted.containsKey("BC01#1"), "the lost record was recovered from the chip");
        // Cảnh báo một lần: người vận hành giờ có thể nạp tiền khi đã biết rõ.
        assertEquals(100_000, app.kiosk.topUp(card, "50000", PIN, NOW.plusMinutes(2)).tx().balanceAfter());
    }

    @Test
    void retryAfterAnUnknownTopUpThatDidNotHappenProceeds() {
        BusCardClient card = issued("BC01", Category.NORMAL, 0);
        assertThrows(ServiceException.class, () -> app.kiosk.topUp(losingTopUpAnswer(card, false), "50000", PIN,
                NOW));
        assertEquals(50_000, app.kiosk.topUp(card, "50000", PIN, NOW.plusMinutes(1)).tx().balanceAfter());
    }

    @Test
    void unauthorizedTopUpHasALabel() {
        assertEquals("Nạp tiền không được cấp phép, Lệch số dư",
                Labels.anomaly("UNAUTHORIZED_TOP_UP,BALANCE_MISMATCH"));
    }

    @Test
    void walletNeedsBackendAndAUsableCard() {
        BusCardClient card = issued("BC01", Category.NORMAL, 0);
        server.setDown(true);
        assertThrows(ServiceException.class, () -> app.kiosk.topUp(card, "50000", PIN, NOW));
        server.setDown(false);
        server.block("BC01", "x", "MANUAL");
        ServiceException e = assertThrows(ServiceException.class, () -> app.kiosk.topUp(card, "50000", PIN, NOW));
        assertTrue(e.getMessage().contains("danh sách đen"));
        assertEquals(0, info().balance());
    }

    // ------------------------------------------------------------------ vé tháng

    @Test
    void sameTypeAndRouteIsExtended() {
        BusCardClient card = issued("BC01", Category.NORMAL, 1_000_000);
        PassPlan first = app.kiosk.planPass(card, PassType.SINGLE_ROUTE, 1, TODAY);
        assertEquals(TODAY.plusDays(30), first.newExpiry());
        assertFalse(first.needsConfirmation());
        app.kiosk.buyPass(card, first, false, PIN, NOW);
        PassPlan again = app.kiosk.planPass(card, PassType.SINGLE_ROUTE, 1, TODAY);
        assertTrue(again.extension());
        assertFalse(again.needsConfirmation());
        app.kiosk.buyPass(card, again, false, PIN, NOW);
        assertEquals(TODAY.plusDays(60), info().passExpiry());
        assertEquals(TODAY.plusDays(60).toString(), server.cards.get("BC01").passExpiry);
    }

    @Test
    void cheapMonthsNeverConvertToAnotherPass() {
        BusCardClient card = issued("BC01", Category.NORMAL, 1_500_000);
        app.kiosk.buyPass(card, app.kiosk.planPass(card, PassType.SINGLE_ROUTE, 1, TODAY), false, PIN, NOW);
        app.kiosk.buyPass(card, app.kiosk.planPass(card, PassType.SINGLE_ROUTE, 1, TODAY), false, PIN, NOW);
        long before = info().balance();

        PassPlan interline = app.kiosk.planPass(card, PassType.INTERLINE, null, TODAY);
        assertTrue(interline.needsConfirmation());
        assertEquals(TODAY.plusDays(30), interline.newExpiry());
        assertThrows(ServiceException.class, () -> app.kiosk.buyPass(card, interline, false, PIN, NOW));
        assertEquals(before, info().balance());
        assertEquals(PassType.SINGLE_ROUTE, info().passType());

        PassPlan otherRoute = app.kiosk.planPass(card, PassType.SINGLE_ROUTE, 32, TODAY);
        assertTrue(otherRoute.needsConfirmation());
        assertEquals(TODAY.plusDays(30), otherRoute.newExpiry());

        app.kiosk.buyPass(card, interline, true, PIN, NOW);
        assertEquals(PassType.INTERLINE, info().passType());
        assertEquals(TODAY.plusDays(30), info().passExpiry());
        assertEquals(before - 280_000, info().balance());
    }

    @Test
    void expiredPassOfAnotherTypeNeedsNoConfirmation() {
        BusCardClient card = issued("BC01", Category.NORMAL, 1_000_000);
        app.kiosk.buyPass(card, app.kiosk.planPass(card, PassType.SINGLE_ROUTE, 1, TODAY), false, PIN, NOW);
        PassPlan later = app.kiosk.planPass(card, PassType.INTERLINE, null, TODAY.plusDays(31));
        assertFalse(later.needsConfirmation());
        assertEquals(TODAY.plusDays(61), later.newExpiry());
    }

    @Test
    void priceComesFromTheBackendQuote() {
        BusCardClient card = issued("BC01", Category.STUDENT, 1_000_000);
        server.interlinePrice = 300_000;
        PassPlan plan = app.kiosk.planPass(card, PassType.INTERLINE, null, TODAY);
        assertEquals(150_000, plan.price());
        server.interlinePrice = 320_000; // thay đổi giữa lúc báo giá và lúc thanh toán
        assertThrows(ServiceException.class, () -> app.kiosk.buyPass(card, plan, false, PIN, NOW));
        assertEquals(1_000_000, info().balance());
    }

    // ------------------------------------------------------------------ hồ sơ & ảnh

    @Test
    void pendingPhotoNeverReachesAnotherCard() {
        issued("BC01", Category.NORMAL, 0, PHOTO_A);
        BusCardClient a = app.slots.getClient();
        app.profiles.unlock(a, PIN);
        app.workspace.choosePhoto(PHOTO_B);

        BusCardClient b = issued("BC02", Category.NORMAL, 0, null);
        assertNull(app.workspace.pendingPhoto());
        assertNull(app.workspace.profile());
        assertThrows(ServiceException.class, () -> app.workspace.choosePhoto(PHOTO_B));
        assertThrows(ServiceException.class, () -> app.profiles.save(b,
                new PassengerProfile("X", TODAY.minusYears(20), "0900000000", Category.NORMAL)));
        app.profiles.unlock(b, PIN);
        app.profiles.save(b, app.workspace.profile());
        assertEquals(0, info().photoLength(), "no photo may appear on card B");
        assertFalse(server.photos.containsKey(server.cards.get("BC02").passengerId));
    }

    @Test
    void ejectClearsUnlockedProfileAndPhoto() {
        BusCardClient a = issued("BC01", Category.NORMAL, 0, PHOTO_A);
        app.profiles.unlock(a, PIN);
        app.workspace.choosePhoto(PHOTO_B);
        app.slots.eject();
        assertFalse(app.workspace.isOpen());
        assertNull(app.workspace.photo());
        assertNull(app.workspace.profile());
    }

    @Test
    void kioskEditsChipAndBackendRecord() {
        BusCardClient card = issued("BC01", Category.STUDENT, 0, PHOTO_A);
        login("kiosk");
        app.profiles.unlock(card, PIN);
        assertArrayEquals(PHOTO_A, app.workspace.photo());
        app.workspace.choosePhoto(PHOTO_B);
        PassengerProfile edited = new PassengerProfile("Tên Mới", TODAY.minusYears(20), "0987654321",
                Category.STUDENT);
        app.profiles.save(card, edited);
        assertEquals(edited, card.readProfile());
        assertArrayEquals(PHOTO_B, card.readPhoto(info().photoLength()));
        long pid = server.cards.get("BC01").passengerId;
        assertEquals("Tên Mới", server.passengers.get(pid).get("fullName"));
        assertArrayEquals(PHOTO_B, server.photos.get(pid));
        assertThrows(ServiceException.class, () -> app.profiles.save(card,
                new PassengerProfile("Tên Mới", TODAY.minusYears(20), "0987654321", Category.DISABLED)));
    }

    @Test
    void savingAProfileDoesNotRevertACategoryChangedByAdmin() {
        BusCardClient card = issued("BC01", Category.STUDENT, 0);
        long pid = server.cards.get("BC01").passengerId;
        server.passengers.get(pid).put("category", "DISABLED");
        login("kiosk");
        app.profiles.unlock(card, PIN);
        app.profiles.save(card, app.workspace.profile());
        assertEquals("DISABLED", server.passengers.get(pid).get("category"));
    }

    // ------------------------------------------------------------------ PIN & lịch sử

    @Test
    void fifthWrongPinLocksCardAndBackendLearnsIt() {
        BusCardClient card = issued("BC01", Category.NORMAL, 0);
        login("kiosk");
        for (int i = 0; i < 5; i++) {
            assertThrows(CardStatusException.class, () -> app.kiosk.verifyPin(card, "0000"));
        }
        assertEquals(CardState.LOCKED, info().state());
        assertEquals("LOCKED", server.cards.get("BC01").state);
        assertEquals("PIN", server.cards.get("BC01").lockReason);
    }

    @Test
    void changePin() {
        BusCardClient card = issued("BC01", Category.NORMAL, 0);
        assertThrows(ServiceException.class, () -> app.kiosk.changePin(card, PIN, "12"));
        app.kiosk.changePin(card, PIN, "8888");
        app.kiosk.verifyPin(card, "8888");
    }

    @Test
    void historyNeedsThePinAndShowsQueuedTransactions() {
        BusCardClient card = issued("BC01", Category.NORMAL, 50_000);
        login("kiosk");
        assertThrows(ServiceException.class, () -> app.kiosk.history(card));
        app.profiles.unlock(card, PIN);
        app.transactions.submit(card.tapIn(1, 101, NOW, 7_000, 0,
                com.buscard.common.CardConstants.RouteMode.FLAT), false);
        KioskService.History h = app.kiosk.history(card);
        assertEquals(1, h.transactions().size());
        assertEquals("TOP_UP", h.transactions().get(0).txType());
        assertEquals(1, h.pending().size());
    }
}
