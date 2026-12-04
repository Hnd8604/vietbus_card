package com.buscard.desktop.service;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.buscard.common.BusCardClient;
import com.buscard.common.CardConstants.CardState;
import com.buscard.common.CardConstants.Category;
import com.buscard.common.CardConstants.LockReason;
import com.buscard.common.CardConstants.PassType;
import com.buscard.common.CardConstants.TxType;
import com.buscard.common.CardInfo;
import com.buscard.common.TxRecord;
import com.buscard.desktop.AppContext;
import com.buscard.desktop.support.CardFaults;
import com.buscard.desktop.support.CardFaults.Faulty;
import com.buscard.desktop.support.FakeBackend;
import com.buscard.desktop.support.FlakyProxy;
import com.buscard.desktop.support.FlakyProxy.Fault;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.Function;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Phát hành, cấp lại và đặt lại PIN bị gián đoạn tại mọi yêu cầu backend (mất trước khi backend thấy, hoặc sau khi
 * backend đã xử lý) và tại mọi APDU (thẻ bị rút trước khi chip thực hiện, hoặc sau), rồi được tiếp tục theo cách màn hình
 * hướng dẫn người vận hành. Đặc tả 1, 3, 4: thẻ cuối cùng hoàn chỉnh, và không có tiền nào được tạo ra hay mất đi qua lần cấp lại.
 */
class SpecIssueInterruptionTest {

    private static final String PIN = "123456";
    private static final String NEW_PIN = "2468";
    private static final LocalDate TODAY = LocalDate.now();
    private static final LocalDateTime AT = TODAY.atTime(10, 0);
    private static final LocalDate EXPIRY = TODAY.plusYears(5);
    private static final byte[] PHOTO = photo();

    @TempDir
    Path root;
    private int stacks;

    private static byte[] photo() {
        byte[] b = new byte[600]; // ba khối trên chip
        for (int i = 0; i < b.length; i++) {
            b[i] = (byte) (i * 7 + 3);
        }
        return b;
    }

    /** Backend, proxy và desktop mới trong thư mục riêng. */
    private final class Stack implements AutoCloseable {
        final FakeBackend server = new FakeBackend();
        final FlakyProxy proxy = new FlakyProxy(server.url());
        final AppContext app = new AppContext(proxy.url(), root.resolve("s" + (++stacks)));
        long passenger;

        Stack() {
            app.backend.login("admin", "admin123");
            app.sync.runOnce();
        }

        BusCardClient insert(String slot) {
            app.slots.insertSavedSimulatedCard(slot);
            return app.slots.getClient();
        }

        CardInfo info() {
            return app.slots.getClient().getInfo();
        }

        /** Thẻ cũ BC01 có 340.000 và vé tháng tuyến 32, một thẻ trắng ở slot_2. */
        Stack withOldCard() {
            passenger = server.addPassenger("Nguyễn Cấp Lại", Category.STUDENT, PHOTO);
            BusCardClient old = insert("BC01");
            app.admin.issue(old, "BC01", EXPIRY, passenger, PIN);
            app.kiosk.topUp(old, "420000", PIN, AT);
            app.kiosk.buyPass(old, app.kiosk.planPass(old, PassType.SINGLE_ROUTE, 32, TODAY), false, PIN, AT);
            assertEquals(340_000, info().balance());
            insert("slot_2");
            return this;
        }

        @Override
        public void close() {
            app.close();
            proxy.close();
            server.close();
        }
    }

    // ------------------------------------------------------------------ người vận hành sau một lỗi

    private IssueResultOrError reissueOnce(Stack s, BusCardClient client) {
        try {
            return new IssueResultOrError(s.app.admin.reissue(client, "BC01", "BC02", EXPIRY, "Thẻ hỏng", NEW_PIN,
                    AT), null);
        } catch (RuntimeException e) {
            return new IssueResultOrError(null, e);
        }
    }

    private record IssueResultOrError(AdminService.IssueResult result, RuntimeException error) {
    }

    /**
     * Những gì màn hình cho phép: thẻ còn trắng chỉ có thể cấp lại lần nữa với cùng form; nếu không thì
     * "Tiếp tục phát hành dở dang" (tiếp tục) với PIN. Tối đa bốn lần thử.
     */
    private void continueReissue(Stack s) {
        RuntimeException last = null;
        for (int i = 0; i < 4; i++) {
            BusCardClient c = s.insert("slot_2");
            try {
                if (c.getInfo().state() == CardState.INSTALLED) {
                    s.app.admin.reissue(c, "BC01", "BC02", EXPIRY, "Thẻ hỏng", NEW_PIN, AT);
                } else {
                    s.app.admin.resume(c, NEW_PIN, AT);
                }
                return;
            } catch (RuntimeException e) {
                last = e;
                s.app.transactions.syncAll();
            }
        }
        throw new AssertionError("reissue could not be completed: " + last, last);
    }

    private void assertReissued(Stack s) {
        BusCardClient c = s.insert("slot_2");
        CardInfo info = c.getInfo();
        assertEquals("BC02", info.cardId());
        assertEquals(CardState.ACTIVE, info.state());
        assertEquals(340_000, info.balance(), "balance moved exactly once");
        assertEquals(PassType.SINGLE_ROUTE, info.passType());
        assertEquals(32, info.passRoute());
        assertEquals(TODAY.plusDays(30), info.passExpiry());
        assertEquals(2, info.txCounter(), "one transfer top-up and one pass, never repeated");
        assertEquals(0, s.server.cards.get("BC02").pendingTransfer);
        assertNull(s.server.cards.get("BC02").transferPass);
        assertEquals("REPLACED", s.server.cards.get("BC01").adminStatus);
        long transferred = ledger(s, "BC02", info);
        long old = ledger(s, "BC01", s.insert("BC01").getInfo());
        assertEquals(420_000, old, "only the cash top-up of the old card");
        assertEquals(340_000, transferred, "sum of top-ups == balance + charges, across the reissue");
        c = s.insert("slot_2");
        c.verifyPin(NEW_PIN);
        assertEquals("Nguyễn Cấp Lại", c.readProfile().fullName());
        assertArrayEquals(PHOTO, c.readPhoto(c.getInfo().photoLength()), "photo on the new card");
        assertNull(s.app.cache.draft("BC02"));
        assertTrue(s.server.anomalies.isEmpty(), s.server.anomalies.toString());
    }

    /** Phát lại sổ cái như trong SpecSupport; trả về tổng các lần nạp. */
    private static long ledger(Stack s, String cardId, CardInfo chip) {
        s.app.transactions.syncAll();
        Map<Long, TxRecord> byCounter = new TreeMap<>();
        synchronized (s.server) {
            s.server.accepted.values().stream().filter(t -> t.cardId().equals(cardId))
                    .forEach(t -> byCounter.put(t.counter(), t));
        }
        long balance = 0;
        long topUps = 0;
        for (long i = 1; i <= chip.txCounter(); i++) {
            TxRecord t = byCounter.get(i);
            assertNotNull(t, cardId + " missing counter " + i);
            balance += t.type() == TxType.TOP_UP ? t.amount() : -t.amount();
            topUps += t.type() == TxType.TOP_UP ? t.amount() : 0;
            assertEquals(balance, t.balanceAfter(), cardId + " counter " + i);
        }
        assertEquals(chip.txCounter(), byCounter.size(), cardId + ": records the chip never made");
        assertEquals(chip.balance(), balance, cardId + ": chip balance vs ledger");
        return topUps;
    }

    /** Chạy {@code attempt} với n = 1, 2, ... cho đến khi không còn chạm tới lỗi; thu thập mọi lần thất bại. */
    private void everyStep(String what, Function<Integer, Boolean> attempt) {
        List<String> failures = new ArrayList<>();
        int n = 1;
        for (; n < 120; n++) {
            try {
                if (!attempt.apply(n)) {
                    break;
                }
            } catch (AssertionError | RuntimeException e) {
                failures.add(what + " #" + n + ": " + e.getMessage());
            }
        }
        assertTrue(n > 3, what + ": the fault was never reached");
        assertTrue(failures.isEmpty(), failures.size() + " of " + (n - 1) + " interruptions not recovered:\n"
                + String.join("\n", failures));
    }

    // ------------------------------------------------------------------ cấp lại

    @ParameterizedTest
    @EnumSource(value = Fault.class, names = {"DROP_BEFORE", "DROP_AFTER"})
    void reissueInterruptedAtEveryBackendRequest(Fault fault) {
        everyStep("reissue " + fault, n -> {
            try (Stack s = new Stack().withOldCard()) {
                s.proxy.failAt(n, fault);
                reissueOnce(s, s.app.slots.getClient());
                boolean fired = s.proxy.faultFired();
                s.proxy.clearFault();
                if (fired) {
                    continueReissue(s);
                }
                assertReissued(s);
                return fired;
            }
        });
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void reissueInterruptedAtEveryApdu(boolean afterExecute) {
        everyStep("reissue apdu after=" + afterExecute, n -> {
            try (Stack s = new Stack().withOldCard()) {
                Faulty f = CardFaults.losing(s.app.slots.getClient(), n, afterExecute);
                reissueOnce(s, f.client);
                if (f.fired()) {
                    continueReissue(s);
                }
                assertReissued(s);
                return f.fired();
            }
        });
    }

    @Test
    void abandonedHalfIssuedReplacementNeverReceivesMoney() {
        try (Stack s = new Stack().withOldCard()) {
            // Người vận hành bỏ dở sau khi chip đã được cá nhân hóa nhưng trước khi backend biết thẻ mới.
            s.proxy.failAt(1, Fault.DROP_BEFORE, "POST /api/cards/BC01/reissue");
            assertThrows(RuntimeException.class, () -> s.app.admin.reissue(s.app.slots.getClient(), "BC01", "BC02",
                    EXPIRY, "Thẻ hỏng", NEW_PIN, AT));
            assertEquals(CardState.PERSONALIZED, s.info().state());
            s.proxy.clearFault();
            // ... và cấp lại sang một thẻ trắng khác.
            BusCardClient other = s.insert("slot_3");
            s.app.admin.reissue(other, "BC01", "BC03", EXPIRY, "Thẻ hỏng", NEW_PIN, AT);
            assertEquals(340_000, s.info().balance());
            // Sau đó có người cắm thẻ bị bỏ dở và nhấn "tiếp tục".
            BusCardClient abandoned = s.insert("slot_2");
            assertThrows(RuntimeException.class, () -> s.app.admin.resume(abandoned, NEW_PIN, AT));
            CardInfo info = s.info();
            assertEquals(0, info.balance());
            assertTrue(info.state() != CardState.ACTIVE || s.server.cards.get("BC02") == null);
            assertEquals(340_000, s.server.cards.get("BC03").balance);
            assertEquals(0, s.server.cards.get("BC03").pendingTransfer);
        }
    }

    // ------------------------------------------------------------------ phát hành lần đầu

    private void continueIssue(Stack s) {
        RuntimeException last = null;
        for (int i = 0; i < 4; i++) {
            BusCardClient c = s.insert("slot_1");
            try {
                if (c.getInfo().state() == CardState.INSTALLED) {
                    s.app.admin.issue(c, "BC07", EXPIRY, s.passenger, PIN);
                } else {
                    s.app.admin.resume(c, PIN, AT);
                }
                return;
            } catch (RuntimeException e) {
                last = e;
            }
        }
        throw new AssertionError("issue could not be completed: " + last, last);
    }

    private void assertIssued(Stack s) {
        BusCardClient c = s.insert("slot_1");
        CardInfo info = c.getInfo();
        assertEquals("BC07", info.cardId());
        assertEquals(CardState.ACTIVE, info.state());
        assertEquals(Category.ELDERLY, info.category());
        assertEquals(1, s.server.cards.size());
        assertEquals("ACTIVE", s.server.status(s.server.cards.get("BC07")));
        assertEquals(s.passenger, s.server.cards.get("BC07").passengerId);
        c.verifyPin(PIN);
        assertEquals("Lê Phát Hành", c.readProfile().fullName());
        assertArrayEquals(PHOTO, c.readPhoto(c.getInfo().photoLength()), "photo written completely");
        assertNull(s.app.cache.draft("BC07"));
    }

    private Stack issueStack() {
        Stack s = new Stack();
        s.passenger = s.server.addPassenger("Lê Phát Hành", Category.ELDERLY, PHOTO);
        s.insert("slot_1");
        return s;
    }

    @ParameterizedTest
    @EnumSource(value = Fault.class, names = {"DROP_BEFORE", "DROP_AFTER"})
    void issueInterruptedAtEveryBackendRequest(Fault fault) {
        everyStep("issue " + fault, n -> {
            try (Stack s = issueStack()) {
                s.proxy.failAt(n, fault);
                try {
                    s.app.admin.issue(s.app.slots.getClient(), "BC07", EXPIRY, s.passenger, PIN);
                } catch (RuntimeException e) {
                    // hiển thị cho người vận hành
                }
                boolean fired = s.proxy.faultFired();
                s.proxy.clearFault();
                if (fired) {
                    continueIssue(s);
                }
                assertIssued(s);
                return fired;
            }
        });
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void issueInterruptedAtEveryApdu(boolean afterExecute) {
        everyStep("issue apdu after=" + afterExecute, n -> {
            try (Stack s = issueStack()) {
                Faulty f = CardFaults.losing(s.app.slots.getClient(), n, afterExecute);
                try {
                    s.app.admin.issue(f.client, "BC07", EXPIRY, s.passenger, PIN);
                } catch (RuntimeException e) {
                    // hiển thị cho người vận hành
                }
                if (f.fired()) {
                    continueIssue(s);
                }
                assertIssued(s);
                return f.fired();
            }
        });
    }

    // ------------------------------------------------------------------ đặt lại PIN

    private Stack pinLockedStack() {
        Stack s = new Stack();
        s.passenger = s.server.addPassenger("Trần Quên PIN", Category.NORMAL, PHOTO);
        BusCardClient c = s.insert("slot_1");
        s.app.admin.issue(c, "BC09", EXPIRY, s.passenger, PIN);
        s.app.kiosk.topUp(c, "50000", PIN, AT);
        for (int i = 0; i < 5; i++) {
            assertThrows(RuntimeException.class, () -> s.app.kiosk.verifyPin(c, "0000"));
        }
        assertEquals(LockReason.PIN, s.info().lockReason());
        assertEquals("LOCKED", s.server.cards.get("BC09").state);
        return s;
    }

    /** Lỗi cho biết nên đặt lại lần nữa hay dùng "Ghi lại hồ sơ từ Backend". */
    private void continueReset(Stack s, RuntimeException error) {
        RuntimeException last = error;
        for (int i = 0; i < 4; i++) {
            BusCardClient c = s.insert("slot_1");
            try {
                if (last != null && last.getMessage() != null && last.getMessage().contains("ghi lại hồ sơ")) {
                    s.app.admin.restoreProfile(c, NEW_PIN);
                } else {
                    s.app.admin.resetPin(c, NEW_PIN);
                }
                return;
            } catch (RuntimeException e) {
                last = e;
            }
        }
        throw new AssertionError("PIN reset could not be completed: " + last, last);
    }

    private void assertReset(Stack s) {
        BusCardClient c = s.insert("slot_1");
        assertEquals(CardState.ACTIVE, c.getInfo().state());
        c.verifyPin(NEW_PIN);
        assertEquals("Trần Quên PIN", c.readProfile().fullName());
        assertArrayEquals(PHOTO, c.readPhoto(c.getInfo().photoLength()));
        assertEquals(50_000, c.getInfo().balance());
        assertEquals("ACTIVE", s.server.cards.get("BC09").state, "backend must know the chip is usable again");
        var tap = s.app.terminal.tapIn(c, s.app.routes.find(1), s.app.routes.find(1).stations().get(0), AT);
        assertTrue(tap.accepted(), "after the reset the passenger can ride: " + tap.message());
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void pinResetInterruptedAtEveryApdu(boolean afterExecute) {
        everyStep("reset pin apdu after=" + afterExecute, n -> {
            try (Stack s = pinLockedStack()) {
                Faulty f = CardFaults.losing(s.app.slots.getClient(), n, afterExecute);
                RuntimeException error = null;
                try {
                    s.app.admin.resetPin(f.client, NEW_PIN);
                } catch (RuntimeException e) {
                    error = e;
                }
                if (f.fired()) {
                    continueReset(s, error);
                }
                assertReset(s);
                return f.fired();
            }
        });
    }

    @ParameterizedTest
    @EnumSource(value = Fault.class, names = {"DROP_BEFORE", "DROP_AFTER"})
    void pinResetInterruptedAtEveryBackendRequest(Fault fault) {
        everyStep("reset pin " + fault, n -> {
            try (Stack s = pinLockedStack()) {
                s.proxy.failAt(n, fault);
                RuntimeException error = null;
                try {
                    s.app.admin.resetPin(s.app.slots.getClient(), NEW_PIN);
                } catch (RuntimeException e) {
                    error = e;
                }
                boolean fired = s.proxy.faultFired();
                s.proxy.clearFault();
                if (fired) {
                    continueReset(s, error);
                }
                assertReset(s);
                return fired;
            }
        });
    }
}
