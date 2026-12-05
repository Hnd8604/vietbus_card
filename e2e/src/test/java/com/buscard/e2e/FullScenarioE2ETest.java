package com.buscard.e2e;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.buscard.common.BusCardClient;
import com.buscard.common.CardConstants;
import com.buscard.common.CardConstants.CardState;
import com.buscard.common.CardConstants.Category;
import com.buscard.common.CardConstants.LockReason;
import com.buscard.common.CardConstants.PassType;
import com.buscard.common.CardInfo;
import com.buscard.common.CardStatusException;
import com.buscard.common.IssuerAuthority;
import com.buscard.common.PassengerProfile;
import com.buscard.common.RsaKeys;
import com.buscard.common.TxRecord;
import com.buscard.desktop.AppContext;
import com.buscard.desktop.net.Api.AuditLog;
import com.buscard.desktop.net.Api.BlacklistEntry;
import com.buscard.desktop.net.Api.Card;
import com.buscard.desktop.net.Api.Passenger;
import com.buscard.desktop.net.Api.PortalCard;
import com.buscard.desktop.net.Api.PortalMe;
import com.buscard.desktop.net.Api.Revenue;
import com.buscard.desktop.net.Api.Role;
import com.buscard.desktop.net.Api.Ridership;
import com.buscard.desktop.net.Api.Route;
import com.buscard.desktop.net.Api.Summary;
import com.buscard.desktop.net.Api.Trip;
import com.buscard.desktop.net.Api.Tx;
import com.buscard.desktop.net.BackendRejectedException;
import com.buscard.desktop.net.OfflineTxQueue.PendingTx;
import com.buscard.desktop.service.AdminService.IssueResult;
import com.buscard.desktop.service.BackgroundSync;
import com.buscard.desktop.service.KioskService.History;
import com.buscard.desktop.service.KioskService.PassPlan;
import com.buscard.desktop.service.KioskService.WalletResult;
import com.buscard.desktop.service.ServiceException;
import com.buscard.desktop.service.TerminalService.TapResult;
import com.buscard.desktop.service.TransactionService.Status;
import java.awt.Color;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.ServerSocket;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.interfaces.RSAPublicKey;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.TreeMap;
import java.util.stream.Collectors;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.MethodOrderer.OrderAnnotation;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.TestMethodOrder;
import org.junit.jupiter.api.io.TempDir;

/**
 * Toàn bộ hệ thống, đầu cuối: backend thật (khởi động bởi {@code scripts/e2e.sh}, URL trong {@code -Dbackend.url}),
 * các service desktop thật của ba máy (Admin, máy bán vé, máy quẹt trên xe, mỗi máy đăng nhập với
 * vai trò riêng) và thẻ JCardSim thật chạy {@code BusCardApplet}. Không có gì là giả.
 *
 * <p>Các bước đi theo 10 tính năng của đặc tả theo thứ tự và xây trên nhau (một câu chuyện hành khách),
 * nên chúng chạy theo thứ tự cố định. Giá trị kỳ vọng lấy từ đặc tả và hợp đồng REST, không phải từ những gì
 * mã nguồn tình cờ làm. Chuyến đi được ghi ngày hai ngày trước (A), hôm qua (B) và hôm nay (T) vào giờ cố định, nên kết quả
 * không phụ thuộc thời điểm build chạy; báo cáo được so dưới dạng chênh lệch với một mốc lấy trước, nên một
 * backend đã có dữ liệu vẫn cho cùng kết luận.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@TestMethodOrder(OrderAnnotation.class)
class FullScenarioE2ETest {

    private static final String URL = System.getProperty("backend.url", "");

    // ngày: A = hai ngày trước, B = hôm qua, T = hôm nay
    private static final LocalDate T = LocalDate.now();
    private static final LocalDate A = T.minusDays(2);
    private static final LocalDate B = T.minusDays(1);
    private static final LocalDate EXPIRY = T.plusYears(5);

    // tuyến tạo sẵn (RouteSeeder của backend): 1 và 32 FLAT, 86 DISTANCE
    private static final int R1 = 1;        // đồng hạng 7.000, vé tháng 140.000
    private static final int R32 = 32;      // đồng hạng 8.000, vé tháng 160.000
    private static final int R86 = 86;      // 5.000 + 2.500/trạm, tối đa 20.000, vé tháng 250.000

    private static final String PIN_S = "123456";
    private static final String PIN_S_CHANGED = "246810";
    private static final String PIN_S_RESET = "135790";
    private static final String PIN_N = "222222";
    private static final String PIN_W = "333333";
    private static final String PIN_E = "444444";
    private static final String PIN_X = "555555";
    private static final String PIN_S2 = "666666";

    @TempDir
    static Path dir;

    private AppContext admin;
    private AppContext kiosk;
    private AppContext terminal;

    private final String run = token();
    private final String idS = "E2E" + run + "-S";     // học sinh, ảnh, PIN, vé tháng, báo mất, cấp lại
    private final String idS2 = "E2E" + run + "-S2";   // thẻ thay thế của S
    private final String idN = "E2E" + run + "-N";     // thường: chuyến theo chặng, tiền phạt, liên tuyến, khóa
    private final String idW = "E2E" + run + "-W";     // thường: số dư thấp, không đủ tiền, ngoại tuyến
    private final String idE = "E2E" + run + "-E";     // người cao tuổi, hết hạn hôm qua, rồi bị thu hồi
    private final String idX = "E2E" + run + "-X";     // người khuyết tật, hết hạn hôm nay (vẫn còn hiệu lực)

    private SimCard cardS;
    private SimCard cardS2;
    private SimCard cardN;
    private SimCard cardNCopy;
    private SimCard cardW;
    private SimCard cardE;
    private SimCard cardX;

    private byte[] photo;
    private long p1;
    private long p2;
    private long p3;
    private long p5;
    private long p6;
    private PassengerProfile profileP1;
    private PassengerProfile editedP1;

    private List<Ridership> baseRidership;
    private List<Revenue> baseRevenue;
    private Summary baseSummary;

    @BeforeAll
    void startMachines() {
        assumeTrue(!URL.isBlank(), "end-to-end tests need -Dbackend.url (run scripts/e2e.sh)");
        admin = new AppContext(URL, dir.resolve("admin-machine"));
        kiosk = new AppContext(URL, dir.resolve("kiosk-machine"));
        terminal = new AppContext(URL, dir.resolve("bus-terminal"));
        assertEquals("ADMIN", admin.backend.login("admin", "admin123").role().name());
        assertEquals("KIOSK", kiosk.backend.login("kiosk", "kiosk123").role().name());
        assertEquals("TERMINAL", terminal.backend.login("terminal", "terminal123").role().name());
        // Máy quẹt tải tuyến và danh sách đen, như đồng bộ nền của nó làm lúc khởi động.
        BackgroundSync.State s = terminal.sync.runOnce();
        assertTrue(s.online() && s.problem() == null, "terminal sync: " + s);
        assertNotNull(terminal.routes.find(R86), "seeded route 86 is missing");

        Path cards = dir.resolve("cards");
        cardS = new SimCard(cards, "card-s");
        cardS2 = new SimCard(cards, "card-s2");
        cardN = new SimCard(cards, "card-n");
        cardW = new SimCard(cards, "card-w");
        cardE = new SimCard(cards, "card-e");
        cardX = new SimCard(cards, "card-x");

        baseRidership = admin.backend.ridership(A, T, null);
        baseRevenue = admin.backend.revenue(A, T, null);
        baseSummary = admin.backend.summary(A, T);
    }

    @AfterAll
    void stopMachines() {
        for (SimCard c : new SimCard[] {cardS, cardS2, cardN, cardNCopy, cardW, cardE, cardX}) {
            if (c != null) {
                c.eject();
            }
        }
        for (AppContext c : new AppContext[] {terminal, kiosk, admin}) {
            if (c != null) {
                c.backend.logout();
                c.close();
            }
        }
    }

    // ================================================================== 1 + 3: hành khách, phát hành, kích hoạt

    @Test
    @Order(10)
    void f1RegisterPassengersWithPhotoAndIssueActivateCards() {
        photo = jpeg();
        profileP1 = new PassengerProfile("Nguyễn Văn An " + run, LocalDate.of(2004, 3, 15), "0912000111",
                Category.STUDENT);
        Passenger saved = admin.admin.savePassenger(null, profileP1, photo);
        p1 = saved.id();
        assertAll("passenger P1 registered with photo",
                () -> assertEquals(Category.STUDENT, saved.category()),
                () -> assertTrue(saved.hasPhoto()),
                () -> assertArrayEquals(photo, admin.backend.photo(p1), "photo stored at the backend"));
        p2 = admin.admin.savePassenger(null, new PassengerProfile("Trần Thị Bình " + run, LocalDate.of(1990, 1, 2),
                "0912000222", Category.NORMAL), null).id();
        p3 = admin.admin.savePassenger(null, new PassengerProfile("Lê Văn Cường " + run, LocalDate.of(1950, 5, 6),
                "0912000333", Category.ELDERLY), null).id();
        p5 = admin.admin.savePassenger(null, new PassengerProfile("Phạm Thị Dung " + run, LocalDate.of(1995, 7, 8),
                "0912000555", Category.NORMAL), null).id();
        p6 = admin.admin.savePassenger(null, new PassengerProfile("Hoàng Văn Em " + run, LocalDate.of(1985, 9, 10),
                "0912000666", Category.DISABLED), null).id();

        BusCardClient s = cardS.insertInto(admin);
        assertEquals(CardState.INSTALLED, s.getInfo().state(), "a new card is blank");
        IssueResult issued = admin.admin.issue(s, idS, EXPIRY, p1, PIN_S);
        Card card = admin.backend.card(idS);
        CardInfo chip = s.getInfo();
        assertAll("card S issued, activated and bound to P1",
                () -> assertEquals("ACTIVE", issued.card().status()),
                () -> assertEquals("ACTIVE", card.status()),
                () -> assertEquals(p1, card.passengerId()),
                () -> assertEquals(Category.STUDENT, card.category()),
                () -> assertEquals(EXPIRY, card.cardExpiry()),
                () -> assertEquals(0, card.balance()),
                () -> assertEquals(CardState.ACTIVE, chip.state()),
                () -> assertEquals(Category.STUDENT, chip.category()),
                () -> assertEquals(idS, chip.cardId()),
                () -> assertEquals(CardConstants.PIN_TRY_LIMIT, chip.pinTriesRemaining()),
                () -> assertEquals(RsaKeys.fromBase64(card.publicKeyX509()), s.getPublicKey(),
                        "backend holds the key generated on the card"));
        // Tính năng 3: hồ sơ và ảnh đã được ghi mã hóa vào chip.
        s.verifyPin(PIN_S);
        assertEquals(profileP1, s.readProfile());
        assertArrayEquals(photo, s.readPhoto(s.getInfo().photoLength()));

        issue(cardN, idN, EXPIRY, p2, PIN_N);
        issue(cardW, idW, EXPIRY, p5, PIN_W);
    }

    // ================================================================== 8: khóa được sinh trên thẻ

    @Test
    @Order(15)
    void f8EveryCardGeneratesItsOwnKeyPairAndAKeyCannotBeRegisteredTwice() {
        var keyS = cardS.insertInto(admin).getPublicKey();
        var keyN = cardN.insertInto(admin).getPublicKey();
        var keyW = cardW.insertInto(admin).getPublicKey();
        assertNotEquals(keyS, keyN);
        assertNotEquals(keyS, keyW);
        assertNotEquals(keyN, keyW);
        BackendRejectedException dup = assertThrows(BackendRejectedException.class, () -> admin.backend.registerCard(
                "E2E" + run + "-DUP", RsaKeys.toBase64(keyN), Category.NORMAL, EXPIRY, p2));
        assertEquals(409, dup.status(), "duplicate public key must be refused");
    }

    // ================================================================== 2: đổi PIN, 5 lần sai, đặt lại

    @Test
    @Order(20)
    void f2ChangePinThenFiveWrongPinsLockTheCardThenResetRestoresTheProfile() {
        BusCardClient s = cardS.insertInto(kiosk);
        kiosk.kiosk.changePin(s, PIN_S, PIN_S_CHANGED);

        s = cardS.insertInto(kiosk);
        BusCardClient fresh = s;
        CardStatusException first = assertThrows(CardStatusException.class,
                () -> kiosk.kiosk.verifyPin(fresh, PIN_S));
        assertEquals(4, first.pinTriesRemaining(), "the old PIN no longer works");
        for (int left = 3; left >= 1; left--) {
            CardStatusException e = assertThrows(CardStatusException.class,
                    () -> kiosk.kiosk.verifyPin(fresh, "000000"));
            assertEquals(left, e.pinTriesRemaining());
        }
        assertEquals(CardState.ACTIVE, s.getInfo().state(), "4 wrong PINs do not lock the card");
        assertThrows(CardStatusException.class, () -> kiosk.kiosk.verifyPin(fresh, "999999"));
        CardInfo locked = s.getInfo();
        assertAll("5th wrong PIN locks the card",
                () -> assertEquals(CardState.LOCKED, locked.state()),
                () -> assertEquals(LockReason.PIN, locked.lockReason()),
                () -> assertEquals(0, locked.pinTriesRemaining()));
        CardStatusException blocked = assertThrows(CardStatusException.class,
                () -> kiosk.kiosk.verifyPin(fresh, PIN_S_CHANGED));
        assertEquals(CardConstants.SW_PIN_BLOCKED, blocked.sw(), "even the right PIN is refused once locked");
        Card atBackend = admin.backend.card(idS);
        assertEquals(CardState.LOCKED, atBackend.state(), "the backend learns the PIN lock");
        assertEquals("LOCKED", atBackend.status());

        // Thẻ bị khóa PIN cũng không lên xe được.
        BusCardClient bus = cardS.insertInto(terminal);
        CardInfo before = bus.getInfo();
        TapResult r = tapIn(bus, R1, 101, at(A, 6, 0));
        assertRefused(r, before, bus.getInfo(), "khóa");

        // Admin đặt lại PIN; chip xóa vùng mã hóa và hồ sơ được ghi lại từ backend.
        BusCardClient adminSlot = cardS.insertInto(admin);
        admin.admin.resetPin(adminSlot, PIN_S_RESET);
        CardInfo after = adminSlot.getInfo();
        assertEquals(CardState.ACTIVE, after.state());
        assertEquals(CardConstants.PIN_TRY_LIMIT, after.pinTriesRemaining());
        assertEquals("ACTIVE", admin.backend.card(idS).status());

        BusCardClient k = cardS.insertInto(kiosk);
        kiosk.profiles.unlock(k, PIN_S_RESET);
        assertEquals(profileP1, kiosk.profiles.workspace().profile(), "profile restored from the backend");
        assertArrayEquals(photo, kiosk.profiles.workspace().photo(), "photo restored from the backend");
    }

    // ================================================================== 3: xem và cập nhật hồ sơ

    @Test
    @Order(30)
    void f3ProfileIsReadableAndEditableOnlyAfterPin() {
        BusCardClient s = cardS.insertInto(kiosk);
        CardStatusException noPin = assertThrows(CardStatusException.class, s::readProfile);
        assertEquals(CardConstants.SW_SECURITY_STATUS, noPin.sw(), "profile needs the PIN");
        // Hợp đồng H4: KIOSK chỉ đọc dữ liệu cá nhân trong phiên chủ thẻ mở bằng PIN của thẻ.
        assertEquals(403, assertThrows(BackendRejectedException.class, () -> kiosk.backend.passenger(p1)).status(),
                "no passenger record for a KIOSK without a cardholder session");
        assertNull(kiosk.backend.card(idS).passengerId(), "no passenger link without a cardholder session");

        kiosk.profiles.unlock(s, PIN_S_RESET);
        assertEquals(profileP1, kiosk.profiles.workspace().profile());
        assertEquals(p1, kiosk.backend.passenger(p1).id(), "the PIN opened a cardholder session for this card");

        PassengerProfile wrongCategory = new PassengerProfile(profileP1.fullName(), profileP1.dateOfBirth(),
                profileP1.phone(), Category.ELDERLY);
        assertThrows(ServiceException.class, () -> kiosk.profiles.save(s, wrongCategory),
                "the kiosk cannot change the priority category");
        assertThrows(BackendRejectedException.class, () -> kiosk.backend.updatePassenger(p1, profileP1.fullName(),
                profileP1.dateOfBirth(), profileP1.phone(), Category.ELDERLY), "KIOSK may not change category");
        assertEquals(Category.STUDENT, admin.backend.passenger(p1).category());

        editedP1 = new PassengerProfile("Nguyễn Văn An B " + run, profileP1.dateOfBirth(), "0987654321",
                Category.STUDENT);
        kiosk.profiles.save(s, editedP1);
        Passenger p = admin.backend.passenger(p1);
        assertAll("backend record updated",
                () -> assertEquals(editedP1.fullName(), p.fullName()),
                () -> assertEquals(editedP1.phone(), p.phone()),
                () -> assertEquals(Category.STUDENT, p.category()),
                () -> assertTrue(p.hasPhoto()));
        BusCardClient again = cardS.insertInto(kiosk);
        again.verifyPin(PIN_S_RESET);
        assertEquals(editedP1, again.readProfile(), "chip profile updated");
        assertArrayEquals(photo, again.readPhoto(again.getInfo().photoLength()), "photo kept");
    }

    // ================================================================== 4: nạp ví, số dư, lịch sử

    @Test
    @Order(40)
    void f4TopUpAtKioskThenBalanceAndHistory() {
        BusCardClient s = cardS.insertInto(kiosk);
        assertThrows(ServiceException.class, () -> kiosk.kiosk.topUp(s, "999", PIN_S_RESET, at(A, 7, 0)),
                "below the 1.000 minimum");
        assertThrows(CardStatusException.class, () -> kiosk.kiosk.topUp(s, "100000", "000000", at(A, 7, 0)),
                "wrong PIN");
        assertEquals(0, s.getInfo().txCounter(), "refused top-ups leave the chip untouched");
        assertEquals(0, s.getInfo().balance());

        WalletResult r = kiosk.kiosk.topUp(s, "100000", PIN_S_RESET, at(A, 7, 0));
        assertAll("top-up S",
                () -> assertEquals(Status.ACCEPTED, r.outcome().status(), r.outcome().message()),
                () -> assertEquals(100_000, r.tx().balanceAfter()),
                () -> assertFalse(r.lowBalance()),
                () -> assertEquals(100_000, s.getInfo().balance()),
                () -> assertEquals(100_000, admin.backend.card(idS).balance()),
                () -> assertEquals(1, admin.backend.card(idS).lastTxCounter()));

        BusCardClient n = cardN.insertInto(kiosk);
        WalletResult rn = kiosk.kiosk.topUp(n, "200000", PIN_N, at(A, 7, 10));
        assertEquals(Status.ACCEPTED, rn.outcome().status(), rn.outcome().message());
        assertEquals(200_000, n.getInfo().balance());
        // Kẻ tấn công dump ảnh chip lúc này, để khôi phục sau khi tiêu tiền (tính năng 8).
        cardNCopy = cardN.copyImageAs("card-n-dump");

        // Lịch sử: chỉ sau khi nhập PIN.
        BusCardClient again = cardS.insertInto(kiosk);
        assertThrows(ServiceException.class, () -> kiosk.kiosk.history(again), "history needs the PIN");
        kiosk.profiles.unlock(again, PIN_S_RESET);
        History h = kiosk.kiosk.history(again);
        assertEquals(1, h.transactions().size(), "history: " + h.transactions());
        Tx t = h.transactions().get(0);
        assertAll("history entry",
                () -> assertEquals("TOP_UP", t.txType()),
                () -> assertEquals(100_000, t.amount()),
                () -> assertEquals(100_000, t.balanceAfter()),
                () -> assertTrue(t.verified()),
                () -> assertNull(t.anomaly()),
                () -> assertTrue(h.pending().isEmpty()));
    }

    // ================================================================== 2 + 5: quẹt đồng hạng, giảm giá học sinh, không PIN

    @Test
    @Order(50)
    void f5FlatTapChargesTheStudentFareWithoutPin() {
        BusCardClient s = cardS.insertInto(terminal); // phiên mới: chưa xác minh PIN
        TapResult r = tapIn(s, R1, 101, at(A, 8, 0));
        assertAccepted(r, 3_500, 96_500, false);
        assertEquals(96_500, admin.backend.card(idS).balance());
    }

    // ================================================================== 5: chuyến theo chặng

    @Test
    @Order(55)
    void f5DistanceTripIsChargedAtTapOutByStops() {
        BusCardClient n = cardN.insertInto(terminal);
        TapResult in = tapIn(n, R86, 8601, at(A, 9, 0));
        assertAccepted(in, 0, 200_000, false);
        assertTrue(n.getInfo().onBoard());
        assertEquals(R86, n.getInfo().tripRoute());
        assertEquals(8601, n.getInfo().tripStation());
        TapResult out = tapOut(n, R86, 8604, at(A, 9, 30));
        assertAccepted(out, 12_500, 187_500, false); // 5.000 + 3 trạm x 2.500
        assertFalse(n.getInfo().onBoard());
    }

    // ================================================================== 5: quên quẹt xuống

    @Test
    @Order(57)
    void f5ForgottenTapOutIsChargedTheMaximumFareAtTheNextBoarding() {
        BusCardClient n = cardN.insertInto(terminal);
        assertAccepted(tapIn(n, R86, 8602, at(A, 17, 0)), 0, 187_500, false);
        TapResult next = tapIn(n, R1, 101, at(B, 8, 0));
        assertAccepted(next, 27_000, 160_500, false); // 20.000 giá tối đa tuyến 86 + 7.000
        assertTrue(next.penalty(), "penalty flagged");
    }

    // ================================================================== 6: vé tháng

    @Test
    @Order(60)
    void f6BuyAndRenewASingleRoutePassThenRideFreeOnlyOnItsRoute() {
        BusCardClient s = cardS.insertInto(kiosk);
        PassPlan plan = kiosk.kiosk.planPass(s, PassType.SINGLE_ROUTE, R32, A);
        assertAll("pass quote: 160.000 at 50% for a student",
                () -> assertEquals(80_000, plan.price()),
                () -> assertEquals(A.plusDays(30), plan.newExpiry()),
                () -> assertFalse(plan.extension()),
                () -> assertFalse(plan.needsConfirmation()));
        assertThrows(CardStatusException.class, () -> kiosk.kiosk.buyPass(s, plan, false, "000000", at(A, 12, 0)));
        assertEquals(PassType.NONE, s.getInfo().passType());
        assertEquals(96_500, s.getInfo().balance());

        WalletResult bought = kiosk.kiosk.buyPass(s, plan, false, PIN_S_RESET, at(A, 12, 0));
        assertAll("pass bought",
                () -> assertEquals(Status.ACCEPTED, bought.outcome().status(), bought.outcome().message()),
                () -> assertEquals(16_500, bought.tx().balanceAfter()),
                () -> assertTrue(bought.lowBalance(), "feature 4: low balance warning at the kiosk"),
                () -> assertEquals(PassType.SINGLE_ROUTE, s.getInfo().passType()),
                () -> assertEquals(R32, s.getInfo().passRoute()),
                () -> assertEquals(A.plusDays(30), s.getInfo().passExpiry()));
        Card c = admin.backend.card(idS);
        assertEquals(PassType.SINGLE_ROUTE, c.passType());
        assertEquals(R32, c.passRoute());
        assertEquals(A.plusDays(30), c.passExpiry());
        // Hợp đồng H4: BUY_PASS có chữ ký bên phát hành; backend không ký mức giá do máy bán vé tự chọn.
        assertThrows(BackendRejectedException.class, () -> s.buyPass(kiosk.backend.issuer(), PassType.INTERLINE, 0,
                A.plusDays(30), 1_000, at(A, 12, 1)), "an underpriced pass is not signed");
        assertEquals(16_500, s.getInfo().balance());
        assertEquals(PassType.SINGLE_ROUTE, s.getInfo().passType());

        WalletResult topUp = kiosk.kiosk.topUp(s, "200000", PIN_S_RESET, at(A, 12, 5));
        assertEquals(216_500, topUp.tx().balanceAfter());
        assertFalse(topUp.lowBalance());

        PassPlan renew = kiosk.kiosk.planPass(s, PassType.SINGLE_ROUTE, R32, B);
        assertTrue(renew.extension(), "same type and route: renewal");
        assertEquals(A.plusDays(60), renew.newExpiry(), "30 days added to the current expiry");
        WalletResult renewed = kiosk.kiosk.buyPass(s, renew, false, PIN_S_RESET, at(B, 7, 0));
        assertEquals(Status.ACCEPTED, renewed.outcome().status(), renewed.outcome().message());
        assertEquals(136_500, renewed.tx().balanceAfter());
        assertEquals(A.plusDays(60), admin.backend.card(idS).passExpiry());

        BusCardClient bus = cardS.insertInto(terminal);
        TapResult free = tapIn(bus, R32, 3201, at(B, 8, 0));
        assertAccepted(free, 0, 136_500, true);

        CardInfo before = bus.getInfo();
        TapResult other = tapIn(bus, R1, 101, at(B, 9, 0));
        assertRefused(other, before, bus.getInfo(), "vé tháng");
        assertEquals(idS, other.walletCardId(), "the passenger may choose to pay by wallet");
        TapResult wallet = terminal.terminal.tapInWithWallet(bus, idS, route(R1), station(R1, 101), at(B, 9, 1));
        assertAccepted(wallet, 3_500, 133_000, false);
    }

    @Test
    @Order(65)
    void f6InterlinePassCoversEveryRouteIncludingDistanceTrips() {
        BusCardClient n = cardN.insertInto(kiosk);
        WalletResult top = kiosk.kiosk.topUp(n, "200000", PIN_N, at(B, 10, 0));
        assertEquals(360_500, top.tx().balanceAfter());
        PassPlan plan = kiosk.kiosk.planPass(n, PassType.INTERLINE, null, B);
        assertEquals(280_000, plan.price());
        WalletResult bought = kiosk.kiosk.buyPass(n, plan, false, PIN_N, at(B, 10, 5));
        assertEquals(Status.ACCEPTED, bought.outcome().status(), bought.outcome().message());
        assertEquals(80_500, bought.tx().balanceAfter());
        Card c = admin.backend.card(idN);
        assertEquals(PassType.INTERLINE, c.passType());
        assertEquals(B.plusDays(30), c.passExpiry());

        BusCardClient bus = cardN.insertInto(terminal);
        assertAccepted(tapIn(bus, R86, 8601, at(B, 11, 0)), 0, 80_500, true);
        assertAccepted(tapOut(bus, R86, 8607, at(B, 11, 40)), 0, 80_500, true);
    }

    // ================================================================== 4 + 7: số dư thấp, không đủ tiền

    @Test
    @Order(70)
    void f7InsufficientFundsIsRefusedShowingTheBalanceAndLowBalanceIsWarned() {
        BusCardClient w = cardW.insertInto(kiosk);
        WalletResult top = kiosk.kiosk.topUp(w, "15999", PIN_W, at(B, 12, 0));
        assertEquals(15_999, top.tx().balanceAfter());
        assertTrue(top.lowBalance(), "low balance warning at the kiosk");

        BusCardClient bus = cardW.insertInto(terminal);
        TapResult ok = tapIn(bus, R32, 3201, at(B, 12, 30));
        assertAccepted(ok, 8_000, 7_999, false);
        assertTrue(ok.lowBalance(), "low balance warning at the validator");

        CardInfo before = bus.getInfo();
        TapResult refused = tapIn(bus, R32, 3202, at(B, 13, 0)); // thiếu 1 đồng so với 8.000
        assertRefused(refused, before, bus.getInfo(), "số dư");
        assertTrue(refused.lowBalance());
        assertEquals(7_999, admin.backend.card(idW).balance());

        BusCardClient k = cardW.insertInto(kiosk);
        assertEquals(57_999, kiosk.kiosk.topUp(k, "50000", PIN_W, at(B, 13, 10)).tx().balanceAfter());
    }

    // ================================================================== 7 + 5: thẻ hết hạn, ngày hết hạn, giảm giá

    @Test
    @Order(75)
    void f7ExpiredCardIsRefusedButACardExpiringTodayStillRidesFreeForDisabled() {
        issue(cardE, idE, B, p3, PIN_E);
        issue(cardX, idX, T, p6, PIN_X);
        assertEquals("EXPIRED", admin.backend.card(idE).status());
        assertEquals("ACTIVE", admin.backend.card(idX).status(), "expiry is inclusive");

        BusCardClient e = cardE.insertInto(terminal);
        CardInfo before = e.getInfo();
        TapResult r = tapIn(e, R1, 101, T.atTime(0, 0));
        assertRefused(r, before, e.getInfo(), "hết hạn");
        BusCardClient ek = cardE.insertInto(kiosk);
        assertThrows(ServiceException.class, () -> kiosk.kiosk.topUp(ek, "10000", PIN_E, T.atTime(0, 0)));

        BusCardClient x = cardX.insertInto(terminal);
        TapResult free = tapIn(x, R1, 101, T.atTime(0, 0));
        assertAccepted(free, 0, 0, false); // người khuyết tật: giảm 100%

        // Tính năng 1: thu hồi, và chip làm theo quyết định của backend.
        Card revoked = admin.admin.revoke(idE, "Thu hồi thẻ hết hạn");
        assertEquals("REVOKED", revoked.status());
        assertTrue(revoked.blacklisted());
        BusCardClient ea = cardE.insertInto(admin);
        admin.admin.applyStatusToChip(ea);
        assertEquals(CardState.REVOKED, ea.getInfo().state());
    }

    // ================================================================== 1 + 7: admin khóa thẻ

    @Test
    @Order(80)
    void f7CardLockedByAdminIsRefusedUntilUnlocked() {
        assertEquals("LOCKED", admin.admin.lock(idN, "Tạm khóa để kiểm tra").status());
        BusCardClient n = cardN.insertInto(terminal);
        CardInfo before = n.getInfo();
        TapResult r = tapIn(n, R1, 101, at(B, 14, 0));
        assertRefused(r, before, n.getInfo(), "khóa");
        assertFalse(r.alert(), "a locked card is not a fraud alert");

        assertEquals("ACTIVE", admin.admin.unlock(idN, "Đã kiểm tra xong").status());
        assertAccepted(tapIn(n, R1, 101, at(B, 14, 30)), 0, 80_500, true);
    }

    // ================================================================== 1 + 7: báo mất, danh sách đen

    @Test
    @Order(85)
    void f1ReportLostWithoutTheCardThenTheCardIsRefusedAndBlacklisted() {
        Card lost = admin.admin.reportLost(idS, "Hành khách báo mất thẻ");
        assertEquals("LOST", lost.status());
        assertTrue(lost.blacklisted());
        assertEquals("LOST", entry(idS).source());

        BusCardClient s = cardS.insertInto(terminal);
        CardInfo before = s.getInfo();
        TapResult r = tapIn(s, R32, 3201, at(B, 15, 0));
        assertFalse(r.accepted());
        assertTrue(r.alert(), "a blacklisted card raises an alert");
        assertTrue(r.message().toLowerCase(Locale.ROOT).contains("danh sách đen"), r.message());
        assertEquals(133_000, r.balance());
        CardInfo after = s.getInfo();
        assertEquals(before.txCounter(), after.txCounter());
        assertEquals(before.balance(), after.balance());
        assertEquals(CardState.LOCKED, after.state(), "the validator locks the chip of a blacklisted card");
    }

    // ================================================================== 1: cấp lại kèm số dư và vé tháng

    @Test
    @Order(90)
    void f1ReissueMovesTheBalanceAndThePassToTheNewCard() {
        BusCardClient fresh = cardS2.insertInto(admin);
        IssueResult r = admin.admin.reissue(fresh, idS, idS2, EXPIRY, "Mất thẻ", PIN_S2, at(B, 15, 30));
        Card c = admin.backend.card(idS2);
        CardInfo chip = fresh.getInfo();
        assertAll("new card S2",
                () -> assertEquals(idS2, r.card().cardId()),
                () -> assertEquals("ACTIVE", c.status()),
                () -> assertEquals(idS, c.replaces()),
                () -> assertEquals(p1, c.passengerId()),
                () -> assertEquals(Category.STUDENT, c.category()),
                () -> assertEquals(133_000, c.balance()),
                () -> assertEquals(0, c.pendingTransfer()),
                () -> assertNull(c.transferPass()),
                () -> assertEquals(PassType.SINGLE_ROUTE, c.passType()),
                () -> assertEquals(R32, c.passRoute()),
                () -> assertEquals(A.plusDays(60), c.passExpiry()),
                () -> assertEquals(133_000, chip.balance()),
                () -> assertEquals(PassType.SINGLE_ROUTE, chip.passType()),
                () -> assertEquals(R32, chip.passRoute()),
                () -> assertEquals(A.plusDays(60), chip.passExpiry()));
        Card old = admin.backend.card(idS);
        assertEquals("REPLACED", old.status());
        assertEquals(idS2, old.replacedBy());
        assertTrue(old.blacklisted());
        assertEquals("REPLACED", entry(idS).source());

        BusCardClient k = cardS2.insertInto(kiosk);
        kiosk.profiles.unlock(k, PIN_S2);
        assertEquals(editedP1, kiosk.profiles.workspace().profile(), "profile copied to the new card");
        assertArrayEquals(photo, kiosk.profiles.workspace().photo());

        BusCardClient bus = cardS2.insertInto(terminal);
        assertAccepted(tapIn(bus, R32, 3201, at(B, 16, 0)), 0, 133_000, true);

        BusCardClient oldCard = cardS.insertInto(terminal);
        CardInfo before = oldCard.getInfo();
        TapResult refused = tapIn(oldCard, R32, 3201, at(B, 16, 5));
        assertFalse(refused.accepted());
        assertEquals(before.txCounter(), oldCard.getInfo().txCounter());
    }

    // ================================================================== 8: sao chép, quay lui, bản ghi giả mạo và phát lại

    @Test
    @Order(95)
    void f8RolledBackImageAndForeignKeyCloneAreRefusedForgedRecordRejectedReplayHarmless() {
        Card before = admin.backend.card(idN);

        BusCardClient dump = cardNCopy.insertInto(terminal);
        assertEquals(1, dump.getInfo().txCounter(), "the dump is the image after the first top-up");
        CardInfo dumpBefore = dump.getInfo();
        TapResult rollback = tapIn(dump, R1, 101, at(B, 17, 0));
        assertFalse(rollback.accepted(), "rolled-back image accepted: " + rollback.message());
        assertTrue(rollback.alert());
        assertEquals(dumpBefore.txCounter(), dump.getInfo().txCounter());
        assertEquals(dumpBefore.balance(), dump.getInfo().balance());

        SimCard fake = new SimCard(dir.resolve("cards"), "card-n-fake");
        BusCardClient f = fake.insertInto(admin);
        KeyPair attacker = rsa();
        f.personalize(idN, EXPIRY, Category.NORMAL, (RSAPublicKey) attacker.getPublic(), "123456");
        f.activate(IssuerAuthority.withKey(attacker.getPrivate()));
        BusCardClient clone = fake.insertInto(terminal);
        assertEquals(idN, clone.getInfo().cardId());
        TapResult cloned = tapIn(clone, R1, 101, at(B, 17, 5));
        assertFalse(cloned.accepted(), "card with a foreign key accepted: " + cloned.message());
        assertTrue(cloned.alert());
        assertEquals(0, clone.getInfo().txCounter());
        fake.eject();

        // Bản ghi bị đổi byte sau khi ký bị từ chối; gửi lại bản thật không thay đổi gì.
        BusCardClient n = cardN.insertInto(terminal);
        TxRecord last = n.getLastTx();
        assertEquals(before.lastTxCounter(), last.counter());
        byte[] tampered = last.raw().clone();
        tampered[21] ^= 0x01; // số tiền
        BackendRejectedException forged = assertThrows(BackendRejectedException.class, () ->
                terminal.backend.postTransaction(idN, last.counter(), b64(tampered), b64(last.signature()),
                        null, null, null));
        assertEquals(403, forged.status());
        terminal.backend.postTransaction(idN, last.counter(), b64(last.raw()), b64(last.signature()), null, null, null);

        Card after = admin.backend.card(idN);
        assertEquals(before.balance(), after.balance());
        assertEquals(before.lastTxCounter(), after.lastTxCounter());
        assertEquals(10, admin.backend.cardTransactions(idN).size());
        // Hợp đồng H4 (fraud-report): ảnh bị quay lui phát hiện trực tuyến ở trên được báo bằng chữ ký của chính
        // thẻ, nên N vào danh sách đen với lý do FRAUD; bản thân các bản ghi giả mạo/phát lại không cộng thêm gì.
        assertTrue(after.blacklisted(), "a rolled-back image detected online is reported as fraud");
    }

    // ================================================================== 10 + 4: máy quẹt ngoại tuyến, xếp hàng rồi đồng bộ

    @Test
    @Order(100)
    void f10OfflineTapsAreQueuedAndSyncedInOrderWhenTheNetworkReturns() throws IOException {
        terminal.backend.setBaseUrl("http://127.0.0.1:" + deadPort());
        try {
            BusCardClient w = cardW.insertInto(terminal);
            TapResult t1 = tapIn(w, R32, 3201, at(B, 18, 0));
            assertQueued(t1, 8_000, 49_999);
            TapResult t2 = tapIn(w, R86, 8601, at(B, 19, 0));
            assertQueued(t2, 0, 49_999);
            TapResult t3 = tapOut(w, R86, 8603, at(B, 19, 20));
            assertQueued(t3, 10_000, 39_999); // 5.000 + 2 trạm x 2.500
            List<Long> queued = terminal.transactions.queue().pendingFor(idW).stream()
                    .filter(p -> !"TOP_UP".equals(p.txType())).map(PendingTx::txCounter).toList();
            assertEquals(List.of(4L, 5L, 6L), queued);
            assertEquals(57_999, admin.backend.card(idW).balance(), "backend not reached yet");
        } finally {
            terminal.backend.setBaseUrl(URL);
        }
        BackgroundSync.State s = terminal.sync.runOnce();
        assertAll("sync after reconnect",
                () -> assertTrue(s.online()),
                () -> assertEquals(0, s.pending(), "queue drained"),
                () -> assertEquals(0, s.rejected(), "nothing rejected: " + terminal.transactions.queue().rejected()));
        Card w = admin.backend.card(idW);
        assertEquals(39_999, w.balance());
        assertEquals(6, w.lastTxCounter());
    }

    // ================================================================== 9: chuyến đi, báo cáo, nhật ký kiểm toán

    @Test
    @Order(110)
    void f9TripsArePairedFromTapsWithPenaltyOnTheForgottenTrip() {
        assertEquals(List.of(
                trip(R1, 101, at(A, 8, 0), null, null, 3_500, 0, false, "COMPLETED"),
                trip(R32, 3201, at(B, 8, 0), null, null, 0, 0, true, "COMPLETED"),
                trip(R1, 101, at(B, 9, 1), null, null, 3_500, 0, false, "COMPLETED")), trips(idS));
        assertEquals(List.of(
                trip(R86, 8601, at(A, 9, 0), 8604, 3, 12_500, 0, false, "COMPLETED"),
                trip(R86, 8602, at(A, 17, 0), null, null, 0, 20_000, false, "UNCLOSED"),
                trip(R1, 101, at(B, 8, 0), null, null, 7_000, 0, false, "COMPLETED"),
                trip(R86, 8601, at(B, 11, 0), 8607, 6, 0, 0, true, "COMPLETED"),
                trip(R1, 101, at(B, 14, 30), null, null, 0, 0, true, "COMPLETED")), trips(idN));
        assertEquals(List.of(
                trip(R32, 3201, at(B, 12, 30), null, null, 8_000, 0, false, "COMPLETED"),
                trip(R32, 3201, at(B, 18, 0), null, null, 8_000, 0, false, "COMPLETED"),
                trip(R86, 8601, at(B, 19, 0), 8603, 2, 10_000, 0, false, "COMPLETED")), trips(idW));
        assertEquals(List.of(trip(R32, 3201, at(B, 16, 0), null, null, 0, 0, true, "COMPLETED")), trips(idS2));
        assertEquals(List.of(trip(R1, 101, T.atTime(0, 0), null, null, 0, 0, false, "COMPLETED")), trips(idX));
        assertEquals(List.of(), trips(idE));
    }

    @Test
    @Order(115)
    void f9RidershipAndRevenueByRouteAndDayAndSummaryHaveExactlyTheScenarioNumbers() {
        Map<String, List<Long>> rides = new TreeMap<>();
        rides.put(A + "/1", List.of(1L, 0L));
        rides.put(A + "/86", List.of(2L, 0L));
        rides.put(B + "/1", List.of(3L, 1L));
        rides.put(B + "/32", List.of(4L, 2L));
        rides.put(B + "/86", List.of(2L, 1L));
        rides.put(T + "/1", List.of(1L, 0L));
        assertEquals(rides, diff(ridership(admin.backend.ridership(A, T, null)), ridership(baseRidership)),
                "ridership [rides, passRides] by day/route");

        Map<String, List<Long>> money = new TreeMap<>();
        money.put(A + "/1", List.of(3_500L, 0L, 0L));
        money.put(A + "/32", List.of(0L, 0L, 80_000L));
        money.put(A + "/86", List.of(12_500L, 0L, 0L));
        money.put(B + "/0", List.of(0L, 0L, 280_000L));
        money.put(B + "/1", List.of(10_500L, 0L, 0L));
        money.put(B + "/32", List.of(16_000L, 0L, 80_000L));
        money.put(B + "/86", List.of(10_000L, 20_000L, 0L));
        assertEquals(money, diff(revenue(admin.backend.revenue(A, T, null)), revenue(baseRevenue)),
                "revenue [fare, penalty, pass] by day/route");

        // Lọc theo tuyến chỉ giữ tuyến đó.
        assertTrue(admin.backend.ridership(A, T, R86).stream().allMatch(r -> r.routeId() == R86));

        Summary now = admin.backend.summary(A, T);
        assertAll("summary differences",
                () -> assertEquals(13, now.rides() - baseSummary.rides(), "rides"),
                () -> assertEquals(4, now.passRides() - baseSummary.passRides(), "passRides"),
                () -> assertEquals(52_500, now.fareRevenue() - baseSummary.fareRevenue(), "fareRevenue"),
                () -> assertEquals(20_000, now.penaltyRevenue() - baseSummary.penaltyRevenue(), "penaltyRevenue"),
                () -> assertEquals(440_000, now.passRevenue() - baseSummary.passRevenue(), "passRevenue"),
                () -> assertEquals(765_999, now.topUpTotal() - baseSummary.topUpTotal(),
                        "topUpTotal: paid top-ups only, not the 133.000 transfer"),
                () -> assertEquals(4, now.activeCards() - baseSummary.activeCards(), "activeCards: N, W, X, S2"),
                () -> assertEquals(3, now.blacklistedCards() - baseSummary.blacklistedCards(),
                        "blacklistedCards: S (replaced), E (revoked), N (rollback reported online, contract H4)"),
                () -> assertEquals(0, now.anomalies() - baseSummary.anomalies(), "anomalies"));

        BackendRejectedException denied = assertThrows(BackendRejectedException.class,
                () -> terminal.backend.ridership(A, T, null));
        assertEquals(403, denied.status(), "reports are for ADMIN");
    }

    @Test
    @Order(120)
    void f9AuditLogRecordsTheAdministrativeAndSecurityEventsOfTheScenario() {
        List<AuditLog> s = audit(idS);
        assertAll("audit of S",
                () -> assertEquals(1, count(s, "CARD_REGISTER", true, null)),
                () -> assertEquals(1, count(s, "CARD_REPORT_LOST", true, null)),
                () -> assertEquals(1, count(s, "CARD_REISSUE", true, idS2)),
                () -> assertEquals(1, count(s, "ISSUER_SIGN", true, "ACTIVATE")),
                () -> assertEquals(1, count(s, "ISSUER_SIGN", true, "UNBLOCK_PIN")),
                () -> assertEquals(1, count(s, "ISSUER_SIGN", true, "TOP_UP 100000")),
                () -> assertEquals(1, count(s, "ISSUER_SIGN", true, "TOP_UP 200000")),
                () -> assertEquals(0, count(s, "FRAUD_DETECTED", false, null) + count(s, "TX_ANOMALY", false, null)));
        List<AuditLog> s2 = audit(idS2);
        assertAll("audit of S2",
                () -> assertEquals(1, count(s2, "ISSUER_SIGN", true, "TOP_UP 133000")),
                () -> assertEquals(1, count(s2, "CARD_TRANSFER_DONE", true, null)),
                () -> assertEquals(1, count(s2, "CARD_PASS_TRANSFER_DONE", true, null)));
        List<AuditLog> n = audit(idN);
        assertAll("audit of N",
                () -> assertEquals(1, count(n, "CARD_REGISTER", true, null)),
                () -> assertEquals(1, count(n, "CARD_LOCK", true, null)),
                () -> assertEquals(1, count(n, "CARD_UNLOCK", true, null)),
                () -> assertEquals(1, count(n, "TX_BAD_SIGNATURE", false, null)),
                () -> assertEquals(0, count(n, "FRAUD_DETECTED", false, null)));
        List<AuditLog> w = audit(idW);
        assertAll("audit of W: activation and two top-ups were signed",
                () -> assertEquals(3, count(w, "ISSUER_SIGN", true, null)),
                () -> assertEquals(0, count(w, "ISSUER_SIGN", false, null)),
                () -> assertEquals(0, count(w, "TX_ANOMALY", false, null)));
        assertEquals(1, count(audit(idE), "CARD_REVOKE", true, null));
        assertEquals(1, count(audit("E2E" + run + "-DUP"), "CARD_REGISTER", false, null));
        assertEquals(1, admin.backend.auditLogs(String.valueOf(p1), "PASSENGER_PHOTO", null, null, 0, 500).items()
                .stream().filter(a -> String.valueOf(p1).equals(a.target()) && a.success()).count());
        assertEquals(1, admin.backend.auditLogs(String.valueOf(p1), "PASSENGER_UPDATE", null, null, 0, 500).items()
                .stream().filter(a -> String.valueOf(p1).equals(a.target()) && a.success()).count());
        for (String user : List.of("admin", "kiosk", "terminal")) {
            assertTrue(admin.backend.auditLogs(user, "LOGIN", T, T, 0, 500).items().stream()
                    .anyMatch(a -> user.equals(a.username()) && a.success()), "LOGIN of " + user);
        }
        BackendRejectedException denied = assertThrows(BackendRejectedException.class,
                () -> kiosk.backend.auditLogs(null, null, null, null, 0, 10));
        assertEquals(403, denied.status(), "the audit log is for ADMIN");
    }

    // ================================================================== 10: dữ liệu cốt lõi trên chip, lịch sử ở backend

    @Test
    @Order(130)
    void f10ChipKeepsOnlyCoreDataWhileTheBackendHoldsTheFullSignedHistory() {
        for (SimCard c : List.of(cardN, cardW, cardS2, cardX)) {
            BusCardClient client = c.insertInto(admin);
            CardInfo chip = client.getInfo();
            Card card = admin.backend.card(chip.cardId());
            List<Tx> txs = admin.backend.cardTransactions(chip.cardId());
            assertEquals(chip.balance(), card.balance(), chip.cardId() + " balance");
            assertEquals(chip.txCounter(), card.lastTxCounter(), chip.cardId() + " counter");
            assertEquals(chip.txCounter(), txs.size(), chip.cardId() + " full history at the backend");
            assertEquals(chip.txCounter(), txs.stream().mapToLong(Tx::txCounter).distinct().count());
            assertTrue(txs.stream().allMatch(t -> t.verified() && t.anomaly() == null), chip.cardId() + ": " + txs);
            assertEquals(chip.txCounter(), client.getLastTx().counter(), "the chip only keeps its last record");
            long replay = 0;
            for (Tx t : txs.stream().sorted(Comparator.comparingLong(Tx::txCounter)).toList()) {
                replay += "TOP_UP".equals(t.txType()) ? t.amount() : -t.amount();
                assertEquals(replay, t.balanceAfter(), chip.cardId() + " ledger at counter " + t.txCounter());
            }
            assertEquals(chip.balance(), replay);
        }
        List<String> ours = List.of(idS, idS2, idN, idW, idE, idX);
        assertEquals(List.of(), admin.backend.transactions(null, null, A, T, true, 0, 500).items().stream()
                .filter(t -> ours.contains(t.cardId())).toList(), "no anomalies on the scenario cards");
    }

    // ================================================================== 8 + 10: bản dump được khôi phục trên máy quẹt ngoại tuyến

    /**
     * Để cuối cùng, vì lỗi ở đây làm thay đổi trạng thái thẻ N. Khi ngoại tuyến, máy quẹt vẫn giữ bộ đếm cuối cùng
     * nó đã thấy của N (10), nên bản dump khôi phục ở bộ đếm 1 có thể chứng minh là bản sao và không được lên xe. Nếu nó vẫn lên được,
     * backend phải bắt được bản ghi thứ hai cùng bộ đếm lúc đồng bộ: 409 và N vào danh sách đen với lý do FRAUD.
     */
    @Test
    @Order(140)
    void f8RestoredDumpIsRefusedOfflineToo() throws IOException {
        long known = terminal.cache.card(idN).lastTxCounter();
        TapResult r;
        CardInfo dumpBefore;
        CardInfo dumpAfter;
        terminal.backend.setBaseUrl("http://127.0.0.1:" + deadPort());
        try {
            BusCardClient dump = cardNCopy.insertInto(terminal);
            dumpBefore = dump.getInfo();
            r = tapIn(dump, R1, 101, at(B, 19, 30));
            dumpAfter = dump.getInfo();
        } finally {
            terminal.backend.setBaseUrl(URL);
        }
        terminal.sync.runOnce();
        Card n = admin.backend.card(idN);
        BlacklistEntry nEntry = admin.backend.blacklist().stream().filter(e -> idN.equals(e.cardId())).findFirst()
                .orElse(null);
        boolean rode = r.accepted();
        assertAll("restored dump offline",
                () -> assertFalse(rode, "offline validator accepted a rolled-back image (chip counter "
                        + dumpBefore.txCounter() + ", validator last saw " + known + "): " + r.message()),
                () -> assertEquals(dumpBefore.txCounter(), dumpAfter.txCounter(), "dump chip written"),
                () -> assertEquals(80_500, n.balance(), "backend balance of N must not follow the dump"),
                () -> assertEquals(10, n.lastTxCounter()),
                () -> {
                    if (rode) { // phòng thủ nhiều lớp ở backend
                        assertNotNull(nEntry, "duplicate counter must blacklist N");
                        assertEquals("FRAUD", nEntry.source());
                        assertEquals(1, terminal.transactions.queue().rejected().size());
                        assertEquals(409, terminal.transactions.queue().rejected().get(0).status());
                    } else {
                        assertTrue(nEntry != null && "FRAUD".equals(nEntry.source()), "N stays on the blacklist as FRAUD (reported online in f8, contract H4)");
                    }
                });
    }

    // ================================================================== 1 + 11: tài khoản nhân viên và tài khoản hành khách

    /**
     * Admin tạo nhân viên quầy mới; nhân viên phải đổi mật khẩu trước khi máy làm được gì. Tại quầy, chủ thẻ X nhập
     * PIN rồi tự mở tài khoản; trên máy riêng, hành khách thấy đúng số dư và lịch sử Backend đã đối soát, rồi tự báo
     * mất: thẻ bị khóa và máy quẹt từ chối. Để cuối vì thẻ X bị khóa.
     */
    @Test
    @Order(150)
    void f11StaffAndPassengerAccounts() {
        String staffName = "e2e.quay." + run.toLowerCase(Locale.ROOT);
        String passengerName = "e2e.hk." + run.toLowerCase(Locale.ROOT);
        AppContext counter = new AppContext(URL, dir.resolve("kiosk-2"));
        AppContext phone = new AppContext(URL, dir.resolve("passenger-machine"));
        try {
            assertTrue(admin.accounts.create(staffName, "Nhân viên quầy " + run, Role.KIOSK, "TamThoi#2026",
                    "TamThoi#2026", null).mustChangePassword());
            assertTrue(counter.backend.login(staffName, "TamThoi#2026").mustChangePassword());
            BackgroundSync.State locked = counter.sync.runOnce();
            assertTrue(locked.online() && locked.problem() == null, "sync before the password change: " + locked);
            assertEquals(403, assertThrows(BackendRejectedException.class, counter.backend::routes).status());
            counter.accounts.changePassword("TamThoi#2026", "QuayMoi#2026", "QuayMoi#2026");
            BackgroundSync.State ready = counter.sync.runOnce();
            assertTrue(ready.online() && ready.problem() == null, "sync after the password change: " + ready);

            BusCardClient x = cardX.insertInto(counter);
            assertThrows(ServiceException.class, () -> counter.kiosk.createPortalAccount(x, passengerName,
                    "HanhKhach#1", "HanhKhach#1"), "no account without the PIN");
            counter.profiles.unlock(x, PIN_X);
            assertNull(counter.kiosk.portalAccount(x));
            assertEquals(passengerName, counter.kiosk.createPortalAccount(x, passengerName, "HanhKhach#1",
                    "HanhKhach#1").username());
            CardInfo chip = x.getInfo();
            cardX.eject();

            assertEquals(Role.PASSENGER, phone.backend.login(passengerName, "HanhKhach#1").role());
            assertNull(phone.sync.runOnce().problem());
            PortalMe me = phone.portal.overview();
            assertEquals(p6, me.passengerId());
            PortalCard mine = me.cards().stream().filter(c -> idX.equals(c.cardId())).findFirst().orElseThrow();
            assertEquals(chip.balance(), mine.balance(), "balance as reconciled by the backend");
            assertEquals(chip.txCounter(), phone.portal.transactions(idX, 0, 500).total());
            assertTrue(mine.canReportLost());
            assertThrows(BackendRejectedException.class, () -> phone.portal.reportLost(mine, "sai-mat-khau", null));
            assertEquals("ACTIVE", admin.backend.card(idX).status());

            assertEquals("LOST", phone.portal.reportLost(mine, "HanhKhach#1", "Rơi trên xe").status());
            assertEquals("LOST", admin.backend.card(idX).status());
            assertEquals("LOST", entry(idX).source());
            terminal.sync.runOnce();
            BusCardClient atTheDoor = cardX.insertInto(terminal);
            TapResult r = tapIn(atTheDoor, R1, 101, at(T, 21, 0));
            assertFalse(r.accepted(), "a card reported lost must be refused: " + r.message());
            AuditLog log = admin.backend.auditLogs(idX, "CARD_REPORT_LOST", T, T, 0, 5).items().get(0);
            assertEquals(passengerName, log.username());
            assertEquals("PASSENGER", log.role());
        } finally {
            cardX.eject();
            counter.backend.logout();
            phone.backend.logout();
            counter.close();
            phone.close();
        }
    }

    // ================================================================== hàm hỗ trợ

    private void issue(SimCard card, String cardId, LocalDate expiry, long passengerId, String pin) {
        BusCardClient c = card.insertInto(admin);
        IssueResult r = admin.admin.issue(c, cardId, expiry, passengerId, pin);
        assertEquals(cardId, r.card().cardId());
        assertEquals(CardState.ACTIVE, c.getInfo().state(), cardId);
    }

    private TapResult tapIn(BusCardClient c, int routeId, int stationId, LocalDateTime when) {
        return terminal.terminal.tapIn(c, route(routeId), station(routeId, stationId), when);
    }

    private TapResult tapOut(BusCardClient c, int routeId, int stationId, LocalDateTime when) {
        return terminal.terminal.tapOut(c, route(routeId), station(routeId, stationId), when);
    }

    private Route route(int id) {
        Route r = terminal.routes.find(id);
        assertNotNull(r, "route " + id);
        return r;
    }

    private com.buscard.desktop.net.Api.Station station(int routeId, int stationId) {
        var s = route(routeId).station(stationId);
        assertNotNull(s, "station " + stationId);
        return s;
    }

    private static LocalDateTime at(LocalDate day, int hour, int minute) {
        return day.atTime(hour, minute);
    }

    private static void assertAccepted(TapResult r, long charged, long balance, boolean passUsed) {
        assertAll("tap " + r.message() + " " + r.notes(),
                () -> assertTrue(r.accepted(), "refused: " + r.message() + " " + r.notes()),
                () -> assertTrue(r.online()),
                () -> assertEquals(Status.ACCEPTED, r.outcome() == null ? null : r.outcome().status(),
                        r.outcome() == null ? "no outcome" : r.outcome().message()),
                () -> assertEquals(charged, r.charged(), "charged"),
                () -> assertEquals(balance, r.balance(), "balance shown"),
                () -> assertEquals(passUsed, r.passUsed(), "pass used"));
    }

    private static void assertQueued(TapResult r, long charged, long balance) {
        assertAll("offline tap " + r.message() + " " + r.notes(),
                () -> assertTrue(r.accepted(), "refused: " + r.message()),
                () -> assertFalse(r.online()),
                () -> assertEquals(Status.QUEUED, r.outcome() == null ? null : r.outcome().status()),
                () -> assertEquals(charged, r.charged()),
                () -> assertEquals(balance, r.balance()));
    }

    /** Đặc tả 7: bị từ chối kèm thông báo và số dư còn lại; chip không bị ghi. */
    private static void assertRefused(TapResult r, CardInfo before, CardInfo after, String keyword) {
        assertAll("refusal",
                () -> assertFalse(r.accepted(), "accepted: " + r.message()),
                () -> assertTrue(r.message() != null && r.message().toLowerCase(Locale.ROOT).contains(keyword),
                        "message should mention '" + keyword + "': " + r.message()),
                () -> assertEquals(before.balance(), r.balance(), "balance shown"),
                () -> assertEquals(0, r.charged()),
                () -> assertEquals(before.txCounter(), after.txCounter(), "chip written"),
                () -> assertEquals(before.balance(), after.balance()));
    }

    private BlacklistEntry entry(String cardId) {
        return admin.backend.blacklist().stream().filter(e -> cardId.equals(e.cardId())).findFirst()
                .orElseThrow(() -> new AssertionError(cardId + " not in the blacklist"));
    }

    record TripView(int route, Integer board, LocalDateTime boardTime, Integer alight, Integer stops, long fare,
                    long penalty, boolean passUsed, String status) {
    }

    private static TripView trip(int route, Integer board, LocalDateTime boardTime, Integer alight, Integer stops,
                                 long fare, long penalty, boolean passUsed, String status) {
        return new TripView(route, board, boardTime, alight, stops, fare, penalty, passUsed, status);
    }

    private List<TripView> trips(String cardId) {
        List<Trip> all = admin.backend.trips(cardId, null, null, null, 0, 500).items();
        return all.stream().map(t -> new TripView(t.routeId(), t.boardStation(), LocalDateTime.parse(t.boardTime()),
                        t.alightStation(), t.stops(), t.fare() == null ? 0 : t.fare(),
                        t.penalty() == null ? 0 : t.penalty(), t.passUsed(), t.status()))
                .sorted(Comparator.comparing(TripView::boardTime)).toList();
    }

    private static Map<String, List<Long>> ridership(List<Ridership> rows) {
        Map<String, List<Long>> m = new HashMap<>();
        for (Ridership r : rows) {
            m.merge(r.date() + "/" + r.routeId(), List.of(r.rides(), r.passRides()), FullScenarioE2ETest::add);
        }
        return m;
    }

    private static Map<String, List<Long>> revenue(List<Revenue> rows) {
        Map<String, List<Long>> m = new HashMap<>();
        for (Revenue r : rows) {
            m.merge(r.date() + "/" + r.routeId(), List.of(r.fareRevenue(), r.penaltyRevenue(), r.passRevenue()),
                    FullScenarioE2ETest::add);
        }
        return m;
    }

    private static List<Long> add(List<Long> a, List<Long> b) {
        List<Long> sum = new ArrayList<>();
        for (int i = 0; i < a.size(); i++) {
            sum.add(a.get(i) + b.get(i));
        }
        return sum;
    }

    /** {@code after - before}, chỉ giữ các khóa đã thay đổi. */
    private static Map<String, List<Long>> diff(Map<String, List<Long>> after, Map<String, List<Long>> before) {
        Map<String, List<Long>> d = new TreeMap<>();
        for (var e : after.entrySet()) {
            List<Long> base = before.get(e.getKey());
            List<Long> delta = new ArrayList<>();
            for (int i = 0; i < e.getValue().size(); i++) {
                delta.add(e.getValue().get(i) - (base == null ? 0 : base.get(i)));
            }
            if (delta.stream().anyMatch(v -> v != 0)) {
                d.put(e.getKey(), delta);
            }
        }
        for (var e : before.entrySet()) {
            if (!after.containsKey(e.getKey())) {
                d.put(e.getKey(), e.getValue().stream().map(v -> -v).collect(Collectors.toList()));
            }
        }
        return d;
    }

    private List<AuditLog> audit(String target) {
        return admin.backend.auditLogs(target, null, null, null, 0, 500).items().stream()
                .filter(a -> target.equals(a.target())).toList();
    }

    /** Các mục có thao tác và kết quả mà detail chứa {@code detail} (số tiền không có dấu phân cách). */
    private static long count(List<AuditLog> logs, String action, boolean success, String detail) {
        return logs.stream().filter(a -> action.equals(a.action()) && a.success() == success)
                .filter(a -> detail == null || (a.detail() != null && a.detail().contains(detail))).count();
    }

    private static byte[] jpeg() {
        BufferedImage img = new BufferedImage(48, 64, BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < 64; y++) {
            for (int x = 0; x < 48; x++) {
                img.setRGB(x, y, new Color(x * 5, y * 4, 120).getRGB());
            }
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try {
            assertTrue(ImageIO.write(img, "jpg", out));
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
        byte[] b = out.toByteArray();
        assertTrue(b.length <= 8 * 1024, "photo too large: " + b.length);
        return b;
    }

    private static KeyPair rsa() {
        try {
            KeyPairGenerator g = KeyPairGenerator.getInstance("RSA");
            g.initialize(1024);
            return g.generateKeyPair();
        } catch (java.security.GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    private static int deadPort() throws IOException {
        try (ServerSocket s = new ServerSocket(0)) {
            return s.getLocalPort(); // đã đóng lại: không có gì lắng nghe ở đó
        }
    }

    private static String b64(byte[] b) {
        return Base64.getEncoder().encodeToString(b);
    }

    private static String token() {
        String abc = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789";
        Random r = new Random();
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 5; i++) {
            sb.append(abc.charAt(r.nextInt(abc.length())));
        }
        return sb.toString();
    }
}
