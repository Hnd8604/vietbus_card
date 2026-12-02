package com.buscard.desktop.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.buscard.common.BusCardClient;
import com.buscard.common.CardConstants.Category;
import com.buscard.desktop.net.Api.Role;
import com.buscard.desktop.support.FlakyProxy;
import com.buscard.desktop.support.SpecSupport;
import java.awt.Component;
import java.awt.Container;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import javax.swing.AbstractButton;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JTabbedPane;
import javax.swing.SwingUtilities;
import org.junit.jupiter.api.Test;

/**
 * Headless checks of the screens: tabs per role (API roles and D9), buttons enabled only for a card they can act on,
 * and no backend call on the event dispatch thread (BackendClient blocks; the UI must stay responsive).
 */
class SpecPanelsTest extends SpecSupport {

    private static final Set<String> ADMIN_ONLY = Set.of("Quản trị thẻ", "Hành khách và thẻ", "Danh sách đen",
            "Báo cáo", "Chuyến đi", "Nhật ký hệ thống", "Cảnh báo gian lận", "Tuyến và giá");

    private static void edt(Runnable r) {
        CountDownLatch done = new CountDownLatch(1);
        AtomicReference<Throwable> error = new AtomicReference<>();
        SwingUtilities.invokeLater(() -> {
            try {
                r.run();
            } catch (Throwable t) {
                error.set(t);
            } finally {
                done.countDown();
            }
        });
        try {
            assertTrue(done.await(4, TimeUnit.SECONDS), "the event dispatch thread is blocked");
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
        if (error.get() != null) {
            throw new AssertionError(error.get());
        }
    }

    private static <T> T onEdt(java.util.function.Supplier<T> s) {
        AtomicReference<T> out = new AtomicReference<>();
        edt(() -> out.set(s.get()));
        return out.get();
    }

    /** Card events reach the panels through invokeLater; let them arrive. */
    private static void settle() {
        edt(() -> { });
        edt(() -> { });
    }

    private MainPanel main(Role role) {
        return onEdt(() -> new MainPanel(app, role, false, () -> { }, () -> { }));
    }

    private static List<String> titles(JTabbedPane tabs) {
        List<String> t = new ArrayList<>();
        for (int i = 0; i < tabs.getTabCount(); i++) {
            t.add(tabs.getTitleAt(i));
        }
        return t;
    }

    private static List<AbstractButton> buttons(Container root, String text) {
        List<AbstractButton> out = new ArrayList<>();
        for (Component c : root.getComponents()) {
            if (c instanceof AbstractButton b && text.equals(b.getText())) {
                out.add(b);
            }
            if (c instanceof Container k) {
                out.addAll(buttons(k, text));
            }
        }
        return out;
    }

    private static AbstractButton button(Container root, String text) {
        List<AbstractButton> b = buttons(root, text);
        assertEquals(1, b.size(), "button '" + text + "'");
        return b.get(0);
    }

    private static boolean enabled(Container root, String text) {
        return onEdt(() -> button(root, text).isEnabled());
    }

    // ------------------------------------------------------------------ tabs per role

    @Test
    void eachRoleSeesOnlyItsScreens() {
        MainPanel a = main(Role.ADMIN);
        List<String> admin = onEdt(() -> titles(a.tabs()));
        assertTrue(admin.containsAll(ADMIN_ONLY), admin.toString());
        assertTrue(admin.contains("Máy bán vé") && admin.contains("Máy quẹt trên xe"), admin.toString());

        MainPanel k = main(Role.KIOSK);
        List<String> kiosk = onEdt(() -> titles(k.tabs()));
        assertTrue(kiosk.contains("Máy bán vé"));
        assertFalse(kiosk.contains("Máy quẹt trên xe"), kiosk.toString());
        assertTrue(kiosk.stream().noneMatch(ADMIN_ONLY::contains), kiosk.toString());

        MainPanel t0 = main(Role.TERMINAL);
        List<String> terminal = onEdt(() -> titles(t0.tabs()));
        assertTrue(terminal.contains("Máy quẹt trên xe"));
        assertFalse(terminal.contains("Máy bán vé"), terminal.toString());
        assertTrue(terminal.stream().noneMatch(ADMIN_ONLY::contains), terminal.toString());
        MainPanel t = main(Role.TERMINAL);
        assertNull(t.kiosk());
        assertNotNull(t.terminal());
    }

    // ------------------------------------------------------------------ buttons follow the card

    @Test
    void terminalButtonsNeedACardAndTapOutOnlyOnDistanceRoutes() {
        issued("BC01", Category.NORMAL, 50_000);
        app.slots.eject();
        MainPanel m = main(Role.TERMINAL);
        TerminalPanel t = m.terminal();
        settle();
        assertFalse(enabled(t, "QUẸT LÊN XE"), "no card");
        assertFalse(enabled(t, "QUẸT XUỐNG XE"));
        app.slots.insertSavedSimulatedCard("BC01");
        settle();
        assertTrue(enabled(t, "QUẸT LÊN XE"));
        @SuppressWarnings("unchecked")
        JComboBox<Object> routes = onEdt(() -> (JComboBox<Object>) firstCombo(t));
        int flat = -1;
        int distance = -1;
        for (int i = 0; i < routes.getItemCount(); i++) {
            String name = routes.getItemAt(i).toString();
            if (name.startsWith("Tuyến 01")) {
                flat = i;
            }
            if (name.startsWith("Tuyến 86")) {
                distance = i;
            }
        }
        int f = flat;
        int d = distance;
        edt(() -> routes.setSelectedIndex(f));
        assertFalse(enabled(t, "QUẸT XUỐNG XE"), "FLAT routes have no tap-out");
        edt(() -> routes.setSelectedIndex(d));
        assertTrue(enabled(t, "QUẸT XUỐNG XE"));
        app.slots.eject();
        settle();
        assertFalse(enabled(t, "QUẸT LÊN XE"), "card removed");
    }

    private static JComboBox<?> firstCombo(Container root) {
        for (Component c : root.getComponents()) {
            if (c instanceof JComboBox<?> b) {
                return b;
            }
            if (c instanceof Container k) {
                JComboBox<?> b = firstCombo(k);
                if (b != null) {
                    return b;
                }
            }
        }
        return null;
    }

    @Test
    void kioskMoneyButtonsOnlyForAnActiveCard() {
        MainPanel m = main(Role.KIOSK);
        KioskPanel k = m.kiosk();
        String[] money = {"Nạp tiền vào thẻ", "Mua / gia hạn vé tháng", "Đổi mã PIN", "Nhập PIN để xem hồ sơ"};
        blank("blank");
        settle();
        for (String b : money) {
            assertFalse(enabled(k, b), "blank card: " + b);
        }
        BusCardClient card = issued("BC01", Category.NORMAL, 50_000);
        app.slots.refreshCardInfo(); // what every panel action does after the service call
        settle();
        for (String b : money) {
            assertTrue(enabled(k, b), "active card: " + b);
        }
        assertFalse(enabled(k, "Lưu hồ sơ (mã hóa AES trên thẻ)"), "profile is locked until the PIN is entered");
        for (int i = 0; i < 5; i++) {
            try {
                app.kiosk.verifyPin(card, "0000");
            } catch (RuntimeException expected) {
                // counted
            }
        }
        app.slots.refreshCardInfo();
        settle();
        for (String b : money) {
            assertFalse(enabled(k, b), "PIN-locked card: " + b);
        }
    }

    @Test
    void adminIssueButtonsOnlyForABlankCardAndMaintenanceOnlyForAnIssuedOne() {
        MainPanel m = main(Role.ADMIN);
        Container admin = onEdt(() -> (Container) m.tabs().getComponentAt(0));
        blank("blank");
        settle();
        assertTrue(enabled(admin, "Phát hành và kích hoạt"));
        assertTrue(enabled(admin, "Cấp lại, chuyển số dư và vé tháng"));
        assertFalse(enabled(admin, "Thu hồi thẻ vĩnh viễn"));
        assertFalse(enabled(admin, "Đặt lại PIN, ghi lại hồ sơ"));
        issued("BC01", Category.NORMAL, 0);
        app.slots.refreshCardInfo(); // what every panel action does after the service call
        settle();
        assertFalse(enabled(admin, "Phát hành và kích hoạt"), "an issued card cannot be issued again");
        assertFalse(enabled(admin, "Cấp lại, chuyển số dư và vé tháng"));
        assertTrue(enabled(admin, "Thu hồi thẻ vĩnh viễn"));
        app.admin.revoke("BC01", "thu hồi");
        app.admin.applyStatusToChip(app.slots.getClient());
        app.slots.refreshCardInfo();
        settle();
        for (String b : new String[] {"Thu hồi thẻ vĩnh viễn", "Gia hạn thẻ", "Đặt lại PIN, ghi lại hồ sơ",
            "Áp trạng thái Backend lên chip", "Phát hành và kích hoạt"}) {
            assertFalse(enabled(admin, b), "revoked chip: " + b);
        }
    }

    // ------------------------------------------------------------------ never block the EDT on the backend

    @Test
    void screensStayResponsiveWhileTheBackendHangs() throws Exception {
        issued("BC01", Category.NORMAL, 50_000);
        app.slots.eject();
        try (FlakyProxy proxy = new FlakyProxy(server.url())) {
            app.backend.setBaseUrl(proxy.url());
            Thread edt = onEdt(Thread::currentThread);
            AtomicBoolean stop = new AtomicBoolean();
            Set<String> seen = new LinkedHashSet<>();
            Thread sampler = new Thread(() -> {
                while (!stop.get()) {
                    StackTraceElement[] st = edt.getStackTrace();
                    if (Arrays.stream(st).anyMatch(e -> e.getClassName().startsWith("com.buscard.desktop.net.Backend")
                            || e.getClassName().startsWith("java.net.http"))) {
                        seen.add(Arrays.stream(st).limit(25).map(String::valueOf)
                                .reduce("", (a, b) -> a + "\n  " + b));
                    }
                    Thread.onSpinWait();
                }
            }, "edt-sampler");
            sampler.setDaemon(true);
            sampler.start();
            proxy.hang();
            try {
                MainPanel m = main(Role.ADMIN);
                JTabbedPane tabs = m.tabs();
                int count = onEdt(tabs::getTabCount);
                for (int i = 0; i < count; i++) {
                    int index = i;
                    edt(() -> tabs.setSelectedIndex(index));
                    Container tab = onEdt(() -> (Container) tabs.getComponentAt(index));
                    for (String text : new String[] {"Tìm", "Xem", "Làm mới", "Xem báo cáo", "Đồng bộ ngay"}) {
                        for (AbstractButton b : onEdt(() -> buttons(tab, text))) {
                            if (b instanceof JButton) {
                                edt(b::doClick);
                            }
                        }
                    }
                }
                app.slots.insertSavedSimulatedCard("BC01");
                settle();
                edt(() -> m.terminal().tap(true));
                edt(() -> { });
            } finally {
                stop.set(true);
                proxy.release();
                sampler.join(2_000);
            }
            assertTrue(seen.isEmpty(), "backend call on the EDT:" + String.join("\n", seen));
        }
    }
}
