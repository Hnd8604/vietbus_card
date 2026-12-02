package com.buscard.desktop.ui;

import com.buscard.common.BusCardClient;
import com.buscard.common.CardConstants.Category;
import com.buscard.common.CardConstants.PassType;
import com.buscard.common.PassengerProfile;
import com.buscard.desktop.AppContext;
import com.buscard.desktop.net.Api.Passenger;
import com.buscard.desktop.net.Api.Role;
import com.buscard.desktop.net.Api.Route;
import com.buscard.desktop.util.PhotoUtils;
import com.formdev.flatlaf.FlatLightLaf;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.GradientPaint;
import java.awt.Graphics2D;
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
 * Screenshots against a REAL backend: data is created through the same services the screens use, operators log in
 * through the login form, and every screen is painted off-screen (needs a DISPLAY for peers; no window is shown).
 * Arguments: backend URL, output directory, empty data directory for the simulated cards.
 */
public final class RealScreenshotTool {

    private static final String PIN = "123456";
    private static final Dimension SIZE = new Dimension(1280, 820);
    private static Path out;
    private static JFrame frame;

    private RealScreenshotTool() {
    }

    public static void main(String[] args) throws Exception {
        String url = args[0];
        out = Path.of(args[1]);
        Files.createDirectories(out);
        FlatLightLaf.setup();
        UiTheme.installLookAndFeelDefaults();
        try (AppContext app = new AppContext(url, Path.of(args[2]))) {
            onEdt(() -> frame = new JFrame());
            String[] cards = seed(app);

            MainPanel admin = login(app, "admin", Role.ADMIN);
            String[] names = {"02-quan-tri-the", "03-hanh-khach", "04-danh-sach-den", "05-bao-cao", "06-chuyen-di",
                "07-nhat-ky", "08-canh-bao-gian-lan", "09-tuyen-va-gia"};
            app.slots.insertSavedSimulatedCard("blank");
            for (int i = 0; i < names.length; i++) {
                int index = i;
                onEdt(() -> admin.tabs().setSelectedIndex(index));
                shot(names[i]);
                if (i == 1) {
                    onEdt(() -> selectInnerTab((JComponent) admin.tabs().getSelectedComponent(), 1));
                    shot("03b-the-da-phat-hanh");
                }
            }

            MainPanel kiosk = login(app, "kiosk", Role.KIOSK);
            BusCardClient card = insert(app, cards[0]);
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

            MainPanel terminal = login(app, "terminal", Role.TERMINAL);
            insert(app, cards[0]);
            onEdt(() -> terminal.terminal().choose(2, 0));
            shot("13-may-quet-san-sang");
            onEdt(() -> terminal.terminal().tap(true));
            shot("14-len-xe-theo-chang");
            onEdt(() -> {
                terminal.terminal().choose(2, 4);
                terminal.terminal().tap(false);
            });
            shot("15-xuong-xe");
            insert(app, cards[2]);
            onEdt(() -> {
                terminal.terminal().choose(0, 1);
                terminal.terminal().tap(true);
            });
            shot("16-ve-thang-sai-tuyen");
            insert(app, cards[3]);
            onEdt(() -> terminal.terminal().tap(true));
            shot("17-the-bao-mat");
            onEdt(() -> terminal.tabs().setSelectedIndex(1));
            shot("18-hang-doi-va-apdu");

            onEdt(() -> install(new LoginPanel(app, " ", l -> { }, () -> { })));
            shot("01-dang-nhap");
        }
        onEdt(() -> frame.dispose());
        System.exit(0);
    }

    /** Passengers and cards created through the services, as an operator would. Returns the card ids. */
    private static String[] seed(AppContext app) throws Exception {
        app.backend.login("admin", "admin123");
        app.sync.runOnce();
        LocalDate expiry = LocalDate.now().plusYears(5);
        LocalDateTime now = LocalDateTime.now();
        String stamp = String.valueOf(System.currentTimeMillis() % 100000);
        Passenger anh = app.admin.savePassenger(null, new PassengerProfile("Nguyễn Thị Minh Anh",
                LocalDate.of(2004, 5, 17), "0912345678", Category.STUDENT), portrait());
        Passenger binh = app.admin.savePassenger(null, new PassengerProfile("Trần Văn Bình",
                LocalDate.of(1988, 9, 2), "0987654321", Category.NORMAL), null);
        Passenger hoa = app.admin.savePassenger(null, new PassengerProfile("Lê Thị Hoa",
                LocalDate.of(1950, 1, 20), "0903111222", Category.ELDERLY), null);
        String[] ids = {"BC" + stamp + "01", "BC" + stamp + "02", "BC" + stamp + "03", "BC" + stamp + "04"};
        long[] owners = {anh.id(), binh.id(), binh.id(), hoa.id()};
        // Card 3 belongs to Bình too: a lost card replaced later is common; here it simply holds a route-32 pass.
        for (int i = 0; i < ids.length; i++) {
            app.slots.insertSavedSimulatedCard(ids[i]);
            app.admin.issue(app.slots.getClient(), ids[i], expiry, owners[i], PIN);
        }
        app.backend.login("kiosk", "kiosk123");
        top(app, ids[0], "200000", now);
        top(app, ids[1], "500000", now);
        top(app, ids[2], "300000", now);
        app.slots.insertSavedSimulatedCard(ids[1]);
        BusCardClient b = app.slots.getClient();
        app.kiosk.buyPass(b, app.kiosk.planPass(b, PassType.INTERLINE, null, LocalDate.now()), false, PIN, now);
        app.slots.insertSavedSimulatedCard(ids[2]);
        BusCardClient c = app.slots.getClient();
        app.kiosk.buyPass(c, app.kiosk.planPass(c, PassType.SINGLE_ROUTE, 32, LocalDate.now()), false, PIN, now);

        app.backend.login("terminal", "terminal123");
        app.sync.runOnce();
        Route r1 = app.routes.find(1);
        Route r86 = app.routes.find(86);
        app.slots.insertSavedSimulatedCard(ids[0]);
        app.terminal.tapIn(app.slots.getClient(), r1, r1.stations().get(0), now.minusMinutes(50));
        app.terminal.tapIn(app.slots.getClient(), r86, r86.stations().get(1), now.minusMinutes(40));
        app.terminal.tapOut(app.slots.getClient(), r86, r86.stations().get(5), now.minusMinutes(10));
        app.slots.insertSavedSimulatedCard(ids[1]);
        app.terminal.tapIn(app.slots.getClient(), r1, r1.stations().get(2), now.minusMinutes(30));
        app.slots.insertSavedSimulatedCard(ids[3]);
        app.terminal.tapIn(app.slots.getClient(), r1, r1.stations().get(0), now.minusMinutes(20));

        app.backend.login("admin", "admin123");
        app.admin.reportLost(ids[3], "Hành khách báo mất thẻ tại quầy");
        app.slots.eject();
        return ids;
    }

    private static void top(AppContext app, String cardId, String amount, LocalDateTime now) {
        app.slots.insertSavedSimulatedCard(cardId);
        app.kiosk.topUp(app.slots.getClient(), amount, PIN, now);
    }

    private static byte[] portrait() throws Exception {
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
        return PhotoUtils.preparePhotoForCard(f);
    }

    /** Logs in through the real login form, then builds the screens of the role. */
    private static MainPanel login(AppContext app, String user, Role role) throws Exception {
        app.slots.eject();
        app.slots.clearListeners();
        app.slots.addListener(app.workspace);
        app.backend.logout();
        LoginPanel[] form = new LoginPanel[1];
        java.util.concurrent.CountDownLatch done = new java.util.concurrent.CountDownLatch(1);
        onEdt(() -> {
            form[0] = new LoginPanel(app, " ", l -> {
                if (l.role() != role) {
                    throw new IllegalStateException("role " + l.role());
                }
                done.countDown();
            }, () -> { });
            install(form[0]);
            form[0].submit(user, user + "123");
        });
        if (!done.await(15, java.util.concurrent.TimeUnit.SECONDS)) {
            throw new IllegalStateException("login failed for " + user);
        }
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
            Thread.sleep(200);
            onEdt(() -> { });
        } while (Async.isBusy());
        onEdt(() -> { });
    }

    private static void shot(String name) throws Exception {
        settle();
        onEdt(() -> {
            frame.pack();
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
}
