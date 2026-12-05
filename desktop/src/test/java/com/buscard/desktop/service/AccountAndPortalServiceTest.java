package com.buscard.desktop.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.buscard.common.BusCardClient;
import com.buscard.common.CardConstants.Category;
import com.buscard.desktop.net.Api.Login;
import com.buscard.desktop.net.Api.PortalAccount;
import com.buscard.desktop.net.Api.PortalCard;
import com.buscard.desktop.net.Api.PortalMe;
import com.buscard.desktop.net.Api.Role;
import com.buscard.desktop.net.Api.Route;
import com.buscard.desktop.net.Api.User;
import com.buscard.desktop.net.BackendRejectedException;
import com.buscard.desktop.support.DesktopTest;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Đặc tả 1 (tài khoản nhân viên) và 11 (tài khoản hành khách) ở tầng service desktop. */
class AccountAndPortalServiceTest extends DesktopTest {

    private static final String TEMP = "TamThoi#2026";
    private static final String OWN = "CuaToi#2026";
    private static final String PASSENGER_PW = "HanhKhach#1";

    @Test
    void inputsAreCheckedBeforeAnythingIsSent() {
        assertEquals("le.van", AccountService.username("  Le.Van "));
        assertThrows(ServiceException.class, () -> AccountService.username("ab"));
        assertThrows(ServiceException.class, () -> AccountService.username("có dấu"));
        assertThrows(ServiceException.class, () -> AccountService.newPassword("1234567", "1234567", "x"));
        assertThrows(ServiceException.class, () -> AccountService.newPassword(TEMP, TEMP + "x", "x"));
        assertThrows(ServiceException.class, () -> AccountService.newPassword("le.van.01", "le.van.01", "Le.Van.01"));
        assertEquals(TEMP, AccountService.newPassword(TEMP, TEMP, "x"));
        int before = server.requests.size();
        assertThrows(ServiceException.class, () -> app.accounts.create("ok.name", "Tên", Role.PASSENGER, TEMP, TEMP,
                null));
        assertThrows(ServiceException.class, () -> app.accounts.create("ok.name", " ", Role.KIOSK, TEMP, TEMP, null));
        assertEquals(before, server.requests.size(), "không gửi gì khi dữ liệu nhập sai");
    }

    @Test
    void aNewStaffAccountMustChangeItsPasswordBeforeSyncingOrWorking() {
        User created = app.accounts.create("Quay.Moi", "Nguyễn Quầy", Role.KIOSK, TEMP, TEMP, 32);
        assertEquals("quay.moi", created.username());
        assertTrue(created.mustChangePassword());
        assertNull(server.accounts.get("quay.moi").routeId, "chỉ máy quẹt được gán tuyến");

        Login login = app.backend.login("quay.moi", TEMP);
        assertTrue(login.mustChangePassword());
        assertFalse(app.backend.canSync());
        assertNull(app.sync.runOnce().problem(), "đồng bộ nền không gọi API khi chưa đổi mật khẩu");
        BackendRejectedException blocked = assertThrows(BackendRejectedException.class, app.backend::routes);
        assertEquals(403, blocked.status());

        BackendRejectedException wrong = assertThrows(BackendRejectedException.class,
                () -> app.accounts.changePassword("sai-mat-khau", OWN, OWN));
        assertTrue(wrong.getMessage().contains("không đúng"), wrong.getMessage());
        assertThrows(ServiceException.class, () -> app.accounts.changePassword(TEMP, TEMP, TEMP));
        app.accounts.changePassword(TEMP, OWN, OWN);
        assertFalse(app.backend.getSession().mustChangePassword());
        assertTrue(app.backend.canSync());
        assertEquals(OWN, server.accounts.get("quay.moi").password);
        assertFalse(app.backend.routes().isEmpty());
    }

    @Test
    void aTerminalKeepsItsRouteAndADisabledAccountSeesWhy() {
        User created = app.accounts.create("xe.32", "Lái xe 32", Role.TERMINAL, TEMP, TEMP, 32);
        assertEquals(32, created.routeId());
        app.accounts.update(created, "Lái xe 32", Role.TERMINAL, false, 32);
        BackendRejectedException refused = assertThrows(BackendRejectedException.class,
                () -> app.backend.login("xe.32", TEMP));
        assertEquals(401, refused.status());
        assertTrue(refused.getMessage().contains("vô hiệu hóa"), refused.getMessage());
        assertThrows(BackendRejectedException.class, () -> app.backend.login("xe.32", "sai-mat-khau"));

        List<Route> all = app.routes.cached();
        assertEquals(List.of(32), TerminalService.routesFor(all, 32).stream().map(Route::routeId).toList());
        assertEquals(all, TerminalService.routesFor(all, null));
        assertTrue(TerminalService.routesFor(all, 64_999).isEmpty());
    }

    @Test
    void passengerPasswordsAreNeverResetByTheAdmin() {
        User passenger = new User("hk.x", "Hành khách", Role.PASSENGER, true, false, null, 1L, null, null);
        int before = server.requests.size();
        assertThrows(ServiceException.class, () -> app.accounts.resetPassword(passenger, TEMP, TEMP));
        assertEquals(before, server.requests.size());
    }

    /** Thẻ đã phát hành, máy bán vé đăng nhập; trả về thẻ. */
    private BusCardClient kioskWithCard(String cardId) {
        BusCardClient card = issued(cardId, Category.STUDENT, 50_000);
        login("kiosk");
        return card;
    }

    @Test
    void theKioskOpensAPassengerAccountOnlyAfterThePinIsEntered() {
        BusCardClient card = kioskWithCard("PA1");
        assertThrows(ServiceException.class, () -> app.kiosk.portalAccount(card));
        assertThrows(ServiceException.class, () -> app.kiosk.createPortalAccount(card, "hk.pa1", PASSENGER_PW,
                PASSENGER_PW));

        app.profiles.unlock(card, PIN);
        assertNull(app.kiosk.portalAccount(card));
        assertThrows(ServiceException.class, () -> app.kiosk.createPortalAccount(card, "hk.pa1", PASSENGER_PW,
                "khac-nhau"));
        PortalAccount created = app.kiosk.createPortalAccount(card, "HK.PA1", PASSENGER_PW, PASSENGER_PW);
        assertEquals("hk.pa1", created.username());
        assertEquals("hk.pa1", app.kiosk.portalAccount(card).username());
        assertEquals("PASSENGER", server.accounts.get("hk.pa1").role);
        BackendRejectedException twice = assertThrows(BackendRejectedException.class,
                () -> app.kiosk.createPortalAccount(card, "hk.pa1b", PASSENGER_PW, PASSENGER_PW));
        assertEquals(409, twice.status());

        app.kiosk.resetPortalPassword(card, "MatKhauMoi#1", "MatKhauMoi#1");
        assertEquals("MatKhauMoi#1", server.accounts.get("hk.pa1").password);
    }

    @Test
    void thePassengerSeesTheirCardAndReportsItLostWithTheirPassword() {
        BusCardClient card = kioskWithCard("PA2");
        app.profiles.unlock(card, PIN);
        app.kiosk.createPortalAccount(card, "hk.pa2", PASSENGER_PW, PASSENGER_PW);
        app.slots.eject();

        Login login = app.backend.login("hk.pa2", PASSENGER_PW);
        assertEquals(Role.PASSENGER, login.role());
        assertFalse(app.backend.canSync());
        assertNull(app.sync.runOnce().problem(), "đồng bộ nền không gọi API nhân viên bằng tài khoản hành khách");

        PortalMe me = app.portal.overview();
        assertEquals("Hành khách PA2", me.fullName());
        PortalCard mine = me.cards().get(0);
        assertEquals("PA2", mine.cardId());
        assertEquals(50_000, mine.balance());
        assertNotNull(mine.balanceAsOf());
        assertTrue(PortalService.balanceNote(mine).contains("đồng bộ gần nhất"));
        assertEquals("TOP_UP", app.portal.transactions("PA2", 0, 50).items().get(0).txType());

        assertThrows(ServiceException.class, () -> app.portal.reportLost(mine, "", null));
        assertThrows(ServiceException.class, () -> app.portal.reportLost(null, PASSENGER_PW, null));
        BackendRejectedException wrong = assertThrows(BackendRejectedException.class,
                () -> app.portal.reportLost(mine, "sai-mat-khau", null));
        assertEquals(400, wrong.status());
        assertEquals("NORMAL", server.cards.get("PA2").adminStatus);

        PortalCard lost = app.portal.reportLost(mine, PASSENGER_PW, "Rơi trên xe");
        assertEquals("LOST", lost.status());
        assertFalse(lost.canReportLost());
        assertTrue(server.blacklist.containsKey("PA2"));
        int before = server.requests.size();
        assertThrows(ServiceException.class, () -> app.portal.reportLost(lost, PASSENGER_PW, null));
        assertEquals(before, server.requests.size());
        assertEquals(403, assertThrows(BackendRejectedException.class, app.backend::blacklist).status());
    }
}
