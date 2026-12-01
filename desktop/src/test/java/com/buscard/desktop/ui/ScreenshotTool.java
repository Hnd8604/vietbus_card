package com.buscard.desktop.ui;

import com.buscard.common.BusCardClient;
import com.buscard.common.CardConstants.Category;
import com.buscard.common.CardConstants.PassType;
import com.buscard.common.CardConstants.RouteMode;
import com.buscard.desktop.AppContext;
import com.buscard.desktop.net.Api.Role;
import com.buscard.desktop.support.FakeBackend;
import com.buscard.desktop.support.SampleData;
import com.buscard.desktop.util.PhotoUtils;
import com.formdev.flatlaf.FlatLightLaf;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.Graphics2D;
import java.awt.GradientPaint;
import java.awt.image.BufferedImage;
import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.LocalDateTime;
import javax.imageio.ImageIO;
import javax.swing.JComponent;
import javax.swing.JFrame;
import javax.swing.JTabbedPane;
import javax.swing.SwingUtilities;

/**
 * Paints every screen to PNG without showing a window (needs a DISPLAY for peers). Real panels, real simulated cards,
 * fake backend. Argument: output directory.
 */
public final class ScreenshotTool {

    private static final String PIN = "123456";
    private static final Dimension SIZE = new Dimension(1280, 820);

    private static Path out;
    private static JFrame frame;

    private ScreenshotTool() {
    }

    public static void main(String[] args) throws Exception {
        out = Path.of(args[0]);
        Files.createDirectories(out);
        Path data = Files.createTempDirectory("vietbus-shots");
        FlatLightLaf.setup();
        UiTheme.installLookAndFeelDefaults();
        try (FakeBackend server = new FakeBackend(); AppContext app = new AppContext(server.url(), data)) {
            SampleData.fillReports(server, LocalDate.now());
            seed(server, app);
            onEdt(() -> frame = new JFrame());

            onEdt(() -> install(new LoginPanel(app, " ", l -> { }, () -> { })));
            shot("01-dang-nhap");
            server.loginFailures.put("kiosk", 5);
            onEdt(() -> {
                LoginPanel locked = new LoginPanel(app, " ", l -> { }, () -> { });
                install(locked);
                locked.submit("kiosk", "sai-mat-khau");
            });
            shot("01b-tai-khoan-tam-khoa");
            server.loginFailures.clear();

            MainPanel admin = open(app, Role.ADMIN, "admin");
            BusCardClient blank = insert(app, "slot_4");
            String[] names = {"02-quan-tri-the", "03-hanh-khach", "04-danh-sach-den", "05-bao-cao", "06-chuyen-di",
                "07-nhat-ky", "08-canh-bao-gian-lan", "09-tuyen-va-gia"};
            for (int i = 0; i < names.length; i++) {
                int index = i;
                onEdt(() -> admin.tabs().setSelectedIndex(index));
                shot(names[i]);
                if (i == 1) {
                    onEdt(() -> ((JTabbedPane) ((PassengerPanel) admin.tabs().getSelectedComponent())
                            .getComponent(0)).setSelectedIndex(1));
                    shot("03b-the-da-phat-hanh");
                }
                if (i == 3) {
                    onEdt(() -> selectInnerTab((JComponent) admin.tabs().getSelectedComponent(), 1));
                    shot("05b-bao-cao-doanh-thu");
                }
            }
            if (blank == null) {
                throw new IllegalStateException();
            }

            MainPanel kiosk = open(app, Role.KIOSK, "kiosk");
            BusCardClient card = insert(app, "slot_1");
            onEdt(() -> kiosk.tabs().setSelectedIndex(0));
            shot("10-may-ban-ve");
            card.verifyPin(PIN);
            app.profiles.reload(card);
            app.slots.refreshCardInfo();
            onEdt(() -> selectInnerTab(kiosk.kiosk(), 1));
            shot("11-ho-so");
            onEdt(() -> {
                selectInnerTab(kiosk.kiosk(), 2);
                kiosk.kiosk().fetchHistory();
            });
            shot("12-lich-su");

            MainPanel terminal = open(app, Role.TERMINAL, "terminal");
            insert(app, "slot_1");
            onEdt(() -> terminal.terminal().choose(2, 0));
            shot("13-may-quet-san-sang");
            onEdt(() -> terminal.terminal().tap(true));
            shot("14-len-xe-phat-va-so-du-thap");
            server.block("BC2026000001", "Gian lận", "MANUAL");
            onEdt(() -> terminal.terminal().tap(false));
            shot("15-the-bi-chan");
            insert(app, "slot_2");
            server.setDown(true);
            onEdt(() -> {
                terminal.terminal().choose(0, 0);
                terminal.terminal().tap(true);
            });
            shot("16-len-xe-ngoai-tuyen");
            server.setDown(false);
            insert(app, "slot_3");
            onEdt(() -> {
                terminal.terminal().choose(0, 1);
                terminal.terminal().tap(true);
            });
            shot("18-ve-thang-sai-tuyen");
            onEdt(() -> terminal.terminal().onPayWallet());
            shot("19-tra-bang-so-du");
            server.setDown(true);
            onEdt(() -> terminal.tabs().setSelectedIndex(1));
            app.sync.runOnce();
            shot("17-hang-doi-va-apdu");
            server.setDown(false);
        }
        onEdt(() -> frame.dispose());
        System.exit(0);
    }

    private static void seed(FakeBackend server, AppContext app) throws Exception {
        app.backend.login("admin", "admin123");
        app.sync.runOnce();
        long student = server.addPassenger("Nguyễn Thị Minh Anh", Category.STUDENT, portrait(data()));
        long normal = server.addPassenger("Trần Văn Bình", Category.NORMAL, null);
        server.addPassenger("Lê Thị Hoa", Category.ELDERLY, null);
        LocalDate expiry = LocalDate.now().plusYears(5);
        LocalDateTime now = LocalDateTime.now();

        app.slots.insertSavedSimulatedCard("slot_2");
        BusCardClient b = app.slots.getClient();
        app.admin.issue(b, "BC2026000002", expiry, normal, PIN);
        app.kiosk.topUp(b, "500000", PIN, now);
        app.kiosk.buyPass(b, app.kiosk.planPass(b, PassType.INTERLINE, null, LocalDate.now()), false, PIN, now);
        server.failNext("POST /api/transactions", 409);
        app.transactions.submit(b.tapIn(1, 101, now, 7_000, 0, RouteMode.FLAT), true);

        app.slots.insertSavedSimulatedCard("slot_3");
        BusCardClient c = app.slots.getClient();
        app.admin.issue(c, "BC2026000003", expiry, normal, PIN);
        app.kiosk.topUp(c, "300000", PIN, now);
        app.kiosk.buyPass(c, app.kiosk.planPass(c, PassType.SINGLE_ROUTE, 32, LocalDate.now()), false, PIN, now);
        server.cards.get("BC2026000003").passengerId = null;

        app.slots.insertSavedSimulatedCard("slot_1");
        BusCardClient a = app.slots.getClient();
        app.admin.issue(a, "BC2026000001", expiry, student, PIN);
        app.kiosk.topUp(a, "30000", PIN, now);
        app.terminal.tapIn(a, app.routes.find(1), app.routes.find(1).stations().get(0), now);
        app.terminal.tapIn(a, app.routes.find(86), app.routes.find(86).stations().get(0), now);
        server.anomalies.put("BC2026000001#2", "COUNTER_GAP");
        server.anomalies.put("BC2026000001#1", "UNAUTHORIZED_TOP_UP");
        server.block("BC2025009999", "Thẻ giả mạo phát hiện trên tuyến 32", "FRAUD");
        app.slots.eject();
    }

    private static Path data() throws Exception {
        BufferedImage img = new BufferedImage(300, 400, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = img.createGraphics();
        g.setPaint(new GradientPaint(0, 0, new Color(0xBAE6FD), 0, 400, new Color(0x0284C7)));
        g.fillRect(0, 0, 300, 400);
        g.setColor(new Color(0xF1C9A5));
        g.fillOval(95, 90, 110, 140);
        g.setColor(new Color(0x334155));
        g.fillOval(50, 250, 200, 220);
        g.dispose();
        File f = File.createTempFile("portrait", ".png");
        f.deleteOnExit();
        ImageIO.write(img, "png", f);
        return f.toPath();
    }

    private static byte[] portrait(Path file) throws Exception {
        return PhotoUtils.preparePhotoForCard(file.toFile());
    }

    private static MainPanel open(AppContext app, Role role, String user) throws Exception {
        app.slots.eject();
        app.slots.clearListeners();
        app.slots.addListener(app.workspace);
        app.backend.login(user, user + "123");
        MainPanel[] holder = new MainPanel[1];
        onEdt(() -> {
            holder[0] = new MainPanel(app, role, false, () -> { }, () -> { });
            install(holder[0]);
        });
        app.sync.setListener(s -> SwingUtilities.invokeLater(() -> holder[0].showState(s)));
        app.sync.runOnce();
        return holder[0];
    }

    private static BusCardClient insert(AppContext app, String slot) throws Exception {
        app.slots.insertSavedSimulatedCard(slot);
        settle();
        return app.slots.getClient();
    }

    private static void selectInnerTab(JComponent root, int index) {
        for (java.awt.Component c : root.getComponents()) {
            if (c instanceof JTabbedPane t) {
                t.setSelectedIndex(index);
            } else if (c instanceof JComponent child) {
                selectInnerTab(child, index);
            }
        }
    }

    private static void install(JComponent panel) {
        frame.setContentPane(panel);
        panel.setPreferredSize(SIZE);
        frame.pack();
    }

    private static void onEdt(Runnable r) throws Exception {
        SwingUtilities.invokeAndWait(r);
    }

    private static void settle() throws Exception {
        do {
            Thread.sleep(150);
            onEdt(() -> { });
        } while (Async.isBusy());
        onEdt(() -> { });
    }

    private static void shot(String name) throws Exception {
        settle();
        onEdt(() -> {
            frame.pack(); // twice: wrapping rows know their width only after the first layout
            invalidateTree(frame.getContentPane());
            frame.validate();
            JComponent content = (JComponent) frame.getContentPane();
            BufferedImage img = new BufferedImage(content.getWidth(), content.getHeight(),
                    BufferedImage.TYPE_INT_RGB);
            Graphics2D g = img.createGraphics();
            content.printAll(g);
            g.dispose();
            try {
                ImageIO.write(img, "png", out.resolve(name + ".png").toFile());
            } catch (java.io.IOException e) {
                throw new IllegalStateException(e);
            }
        });
    }

    private static void invalidateTree(java.awt.Component c) {
        c.invalidate();
        if (c instanceof java.awt.Container k) {
            for (java.awt.Component child : k.getComponents()) {
                invalidateTree(child);
            }
        }
    }
}
