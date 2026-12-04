package com.buscard.desktop.demo;

import com.buscard.common.BusCardClient;
import com.buscard.common.CardConstants.Category;
import com.buscard.common.CardConstants.PassType;
import com.buscard.common.CardInfo;
import com.buscard.common.PassengerProfile;
import com.buscard.desktop.AppContext;
import com.buscard.desktop.card.CardSlotManager;
import com.buscard.desktop.net.Api.Page;
import com.buscard.desktop.net.Api.Route;
import com.buscard.desktop.net.Api.Station;
import com.buscard.desktop.net.Api.Summary;
import com.buscard.desktop.net.Api.Tx;
import com.buscard.desktop.service.BackgroundSync;
import com.buscard.desktop.service.KioskService.PassPlan;
import com.buscard.desktop.service.KioskService.WalletResult;
import com.buscard.desktop.service.Money;
import com.buscard.desktop.service.TerminalService.TapResult;
import com.buscard.desktop.service.TransactionService.Status;
import java.awt.Color;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Path;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Random;
import javax.imageio.ImageIO;

/**
 * Fills an empty system with a week of demo data by driving the real desktop services against the real backend
 * and real JCardSim cards, exactly as the Admin, ticket kiosk and on-bus validator would. Every balance and counter
 * at the backend therefore comes from records signed by the cards, and reconciliation must find no anomaly.
 *
 * <p>Arguments: {@code <backendUrl> <cardsDir> <workDir>}. {@code cardsDir} is where the desktop app looks for
 * simulated cards ({@code slot_1..3} plus one folder per extra card); {@code workDir} holds the throwaway caches of
 * the three simulated machines. Passwords come from {@code BUSCARD_*_PASSWORD}, defaulting to the demo ones.
 *
 * <p>The random generator has a fixed seed, so the same day produces the same data.
 */
public final class DemoSeeder {

    static final String PIN = "123456";
    static final int DAYS = 7;
    /** A card without top-ups stops riding below this: a student still pays route 01/32, not route 86. */
    static final long LOW_CARD_FLOOR = 8_000;

    private static final int R1 = 1;
    private static final int R32 = 32;
    private static final int R86 = 86;

    /** How a passenger travels during the week. */
    record Plan(int[] routes, double weekdayRate, double weekendRate, long firstTopUp, long topUpBelow,
                long topUpAmount, PassType pass, int passRoute) {

        static Plan wallet(long firstTopUp, int... routes) {
            return new Plan(routes, 0.9, 0.4, firstTopUp, 25_000, 100_000, PassType.NONE, 0);
        }

        Plan rates(double weekday, double weekend) {
            return new Plan(routes, weekday, weekend, firstTopUp, topUpBelow, topUpAmount, pass, passRoute);
        }

        /** Never topped up again: rides only while the balance lasts. */
        Plan noTopUps() {
            return new Plan(routes, weekdayRate, weekendRate, firstTopUp, 0, 0, pass, passRoute);
        }

        Plan withPass(PassType type, int route) {
            return new Plan(routes, weekdayRate, weekendRate, firstTopUp, topUpBelow, topUpAmount, type, route);
        }
    }

    /** What the admin does to the card once its week of rides is recorded. */
    enum Ending { NONE, LOCK, LOST, BLACKLIST }

    record Person(String slot, String cardId, String name, LocalDate dob, String phone, Category category,
                  Plan plan, LocalDate expiry, Ending ending, String note) {
    }

    private final AppContext admin;
    private final AppContext kiosk;
    private final AppContext terminal;
    private final Path cardsDir;
    private final LocalDate today = LocalDate.now();
    private final LocalDateTime cutoff = LocalDateTime.now().minusMinutes(2);
    private final Random random = new Random(20_261_204L);
    private int taps;
    private int topUps;
    private int passes;

    private DemoSeeder(String url, Path cardsDir, Path workDir) {
        this.cardsDir = cardsDir;
        admin = new AppContext(url, workDir.resolve("admin"));
        kiosk = new AppContext(url, workDir.resolve("kiosk"));
        terminal = new AppContext(url, workDir.resolve("terminal"));
    }

    public static void main(String[] args) {
        if (args.length != 3) {
            System.err.println("Dùng: DemoSeeder <backendUrl> <cardsDir> <workDir>");
            System.exit(2);
        }
        DemoSeeder seeder = new DemoSeeder(args[0], Path.of(args[1]), Path.of(args[2]));
        int code;
        try {
            code = seeder.run();
        } catch (RuntimeException e) {
            System.err.println("SEED THẤT BẠI: " + e.getMessage());
            e.printStackTrace();
            code = 1;
        } finally {
            seeder.close();
        }
        System.exit(code);
    }

    private int run() {
        login(admin, "admin");
        login(kiosk, "kiosk");
        login(terminal, "terminal");
        BackgroundSync.State s = terminal.sync.runOnce();
        if (!s.online() || s.problem() != null) {
            throw new IllegalStateException("Máy quẹt không đồng bộ được tuyến/danh sách đen: " + s);
        }
        if (admin.backend.cards(null, null, 0, 1).total() > 0) {
            throw new IllegalStateException("Backend đã có thẻ, chỉ seed trên dữ liệu trống (dùng scripts/seed-demo.sh)");
        }

        List<Person> people = cast();
        System.out.println("== Đăng ký hành khách và phát hành " + people.size() + " thẻ ==");
        List<Rider> riders = new ArrayList<>();
        for (Person p : people) {
            riders.add(issue(p));
        }
        registerWithoutCard("Lê Thu Hà", LocalDate.of(2003, 11, 20), "0987654321", Category.STUDENT);

        System.out.println("== Mô phỏng " + DAYS + " ngày đi lại (" + today.minusDays(DAYS - 1L) + " → " + today + ") ==");
        for (Event e : timeline(riders)) {
            e.run();
        }

        System.out.println("== Thao tác quản trị cuối tuần ==");
        for (Rider r : riders) {
            finish(r);
        }
        return verify(riders);
    }

    // ================================================================== cast

    private List<Person> cast() {
        LocalDate expiry = today.plusYears(5);
        return List.of(
                new Person("slot_1", "VB26000001", "Nguyễn Minh Anh", LocalDate.of(2004, 3, 15), "0912000001",
                        Category.STUDENT, Plan.wallet(100_000, R32, R32, R1), expiry, Ending.NONE,
                        "HSSV, đi tuyến 32 tới Bách Khoa, demo quẹt/nạp tiền"),
                new Person("slot_2", "VB26000002", "Trần Quốc Bảo", LocalDate.of(1988, 7, 2), "0912000002",
                        Category.NORMAL, Plan.wallet(300_000, R32, R32, R32, R86).withPass(PassType.SINGLE_ROUTE, R32),
                        expiry, Ending.NONE, "vé tháng tuyến 32: quẹt tuyến 32 không trừ tiền"),
                new Person("demo-04", "VB26000004", "Phạm Văn Cường", LocalDate.of(1955, 1, 9), "0912000004",
                        Category.ELDERLY, Plan.wallet(50_000, R1).rates(0.7, 0.6), expiry, Ending.NONE,
                        "người cao tuổi, miễn phí"),
                new Person("demo-05", "VB26000005", "Hoàng Thị Dung", LocalDate.of(1979, 5, 21), "0912000005",
                        Category.NORMAL, Plan.wallet(200_000, R1, R1, R32), expiry, Ending.NONE, "đi làm tuyến 01"),
                new Person("demo-06", "VB26000006", "Vũ Đức Huy", LocalDate.of(2002, 12, 1), "0912000006",
                        Category.STUDENT, Plan.wallet(150_000, R86, R86, R1), expiry, Ending.NONE,
                        "HSSV, tuyến 86 theo chặng"),
                new Person("demo-07", "VB26000007", "Đặng Thị Lan", LocalDate.of(1992, 9, 14), "0912000007",
                        Category.NORMAL, Plan.wallet(400_000, R1, R32, R86).withPass(PassType.INTERLINE, 0), expiry,
                        Ending.NONE, "vé tháng liên tuyến"),
                new Person("demo-08", "VB26000008", "Bùi Văn Khánh", LocalDate.of(1985, 4, 30), "0912000008",
                        Category.DISABLED, Plan.wallet(50_000, R32, R1).rates(0.6, 0.3), expiry, Ending.NONE,
                        "người khuyết tật, miễn phí"),
                new Person("demo-09", "VB26000009", "Ngô Thị Mai", LocalDate.of(1996, 2, 11), "0912000009",
                        Category.NORMAL, Plan.wallet(300_000, R86, R86, R32).rates(0.8, 0.6), expiry, Ending.NONE,
                        "hay đi sân bay tuyến 86"),
                new Person("demo-10", "VB26000010", "Đỗ Minh Quân", LocalDate.of(2005, 8, 8), "0912000010",
                        Category.STUDENT, Plan.wallet(30_000, R32).noTopUps(), expiry, Ending.NONE,
                        "số dư thấp: demo cảnh báo và không đủ tiền"),
                new Person("demo-11", "VB26000011", "Lý Văn Sơn", LocalDate.of(1990, 10, 3), "0912000011",
                        Category.NORMAL, Plan.wallet(200_000, R1, R86), expiry, Ending.LOCK, "bị Admin khóa"),
                new Person("demo-12", "VB26000012", "Trịnh Thị Thảo", LocalDate.of(2001, 6, 17), "0912000012",
                        Category.STUDENT, Plan.wallet(100_000, R32, R1), expiry, Ending.LOST,
                        "báo mất: quẹt sẽ bị từ chối và chip bị khóa"),
                new Person("demo-13", "VB26000013", "Mai Văn Tùng", LocalDate.of(1983, 3, 25), "0912000013",
                        Category.NORMAL, Plan.wallet(200_000, R86, R1), expiry, Ending.BLACKLIST,
                        "danh sách đen: nghi sao chép thẻ"),
                new Person("demo-14", "VB26000014", "Phan Thị Yến", LocalDate.of(1958, 12, 12), "0912000014",
                        Category.ELDERLY, null, today.minusDays(1), Ending.NONE, "thẻ đã hết hạn hôm qua"));
    }

    // ================================================================== issuing

    /** One card and what is known of it while the week is simulated. */
    final class Rider {
        final Person person;
        final SimCard card;
        LocalDateTime last = LocalDateTime.MIN;

        Rider(Person person) {
            this.person = person;
            this.card = new SimCard(cardsDir, person.slot());
        }

        Person person() {
            return person;
        }
    }

    private Rider issue(Person p) {
        Rider r = new Rider(p);
        PassengerProfile profile = new PassengerProfile(p.name(), p.dob(), p.phone(), p.category());
        long passengerId = admin.admin.savePassenger(null, profile, photo(p.name(), p.category())).id();
        BusCardClient c = r.card.insertInto(admin);
        admin.admin.issue(c, p.cardId(), p.expiry(), passengerId, PIN);
        r.card.eject();
        System.out.printf("  %-8s %s  %-16s %s%n", p.slot(), p.cardId(), p.name(), p.note());
        return r;
    }

    private void registerWithoutCard(String name, LocalDate dob, String phone, Category category) {
        admin.admin.savePassenger(null, new PassengerProfile(name, dob, phone, category), photo(name, category));
        System.out.printf("  (chưa có thẻ) %s: dùng để demo phát hành thẻ vào slot_3%n", name);
    }

    // ================================================================== the week

    /** Something a card does at a given time; all events run in time order. */
    record Event(LocalDateTime at, int order, Runnable action) {
        void run() {
            action.run();
        }
    }

    private List<Event> timeline(List<Rider> riders) {
        List<Event> events = new ArrayList<>();
        int order = 0;
        for (Rider r : riders) {
            Plan plan = r.person().plan();
            if (plan == null) {
                continue;
            }
            LocalDate first = today.minusDays(DAYS - 1L);
            LocalDateTime start = first.atTime(6, 0).plusMinutes(random.nextInt(30));
            events.add(new Event(start, order++, () -> topUp(r, plan.firstTopUp(), start)));
            if (plan.pass() != PassType.NONE) {
                LocalDateTime buy = start.plusMinutes(3);
                events.add(new Event(buy, order++, () -> buyPass(r, plan.pass(), plan.passRoute(), buy)));
            }
            for (LocalDate day = first; !day.isAfter(today); day = day.plusDays(1)) {
                boolean weekend = day.getDayOfWeek() == DayOfWeek.SATURDAY || day.getDayOfWeek() == DayOfWeek.SUNDAY;
                double rate = weekend ? plan.weekendRate() : plan.weekdayRate();
                LocalTime[] slots = {LocalTime.of(6, 30), LocalTime.of(11, 0), LocalTime.of(16, 30)};
                int[] spread = {120, 150, 120};
                for (int i = 0; i < slots.length; i++) {
                    // morning and evening rides are the rule, a midday ride the exception
                    double chance = i == 1 ? rate * 0.25 : rate;
                    if (random.nextDouble() >= chance) {
                        continue;
                    }
                    LocalDateTime at = day.atTime(slots[i]).plusMinutes(random.nextInt(spread[i]));
                    int route = plan.routes()[random.nextInt(plan.routes().length)];
                    if (at.plusHours(1).isAfter(cutoff)) {
                        continue; // not in the future, and a distance trip must have ended by now
                    }
                    events.add(new Event(at, order++, () -> ride(r, route, at)));
                }
            }
        }
        events.sort(Comparator.comparing(Event::at).thenComparingInt(Event::order));
        return events;
    }

    private void ride(Rider r, int routeId, LocalDateTime at) {
        Route route = route(routeId);
        List<Station> stations = route.stations().stream().sorted(Comparator.comparingInt(Station::sequenceOrder))
                .toList();
        Plan plan = r.person().plan();
        BusCardClient c = r.card.insertInto(terminal);
        CardInfo info = c.getInfo();
        boolean hasPass = info.hasValidPass(at.toLocalDate());
        boolean passRide = hasPass && (info.passType() == PassType.INTERLINE || info.passRoute() == routeId);
        // a pass for another route: the passenger agrees to pay this ride from the wallet
        boolean wallet = hasPass && !passRide;
        long worst = route.maxFare();
        if (!passRide && info.balance() < worst + 5_000) {
            if (plan.topUpBelow() > 0) {
                r.card.eject();
                topUp(r, plan.topUpAmount(), at.minusMinutes(8));
                c = r.card.insertInto(terminal);
            } else if (info.balance() < LOW_CARD_FLOOR) {
                r.card.eject();
                return; // the low-balance card keeps enough for a cheap flat ride but not for route 86
            }
        }
        if (route.mode().name().equals("DISTANCE")) {
            int from = random.nextInt(stations.size() - 1);
            int to = from + 1 + random.nextInt(stations.size() - from - 1);
            check(r, board(c, r, wallet, route, stations.get(from), at), "lên xe");
            LocalDateTime off = at.plusMinutes(6L * (to - from) + random.nextInt(5));
            check(r, terminal.terminal.tapOut(c, route, stations.get(to), off), "xuống xe");
            r.last = off;
        } else {
            Station board = stations.get(random.nextInt(stations.size()));
            check(r, board(c, r, wallet, route, board, at), "lên xe");
            r.last = at;
        }
        r.card.eject();
    }

    private TapResult board(BusCardClient c, Rider r, boolean wallet, Route route, Station station,
                            LocalDateTime at) {
        return wallet ? terminal.terminal.tapInWithWallet(c, r.person().cardId(), route, station, at)
                : terminal.terminal.tapIn(c, route, station, at);
    }

    private void check(Rider r, TapResult t, String what) {
        if (!t.accepted() || t.outcome() == null || t.outcome().status() != Status.ACCEPTED) {
            throw new IllegalStateException(r.person().cardId() + " " + what + " không được chấp nhận: " + t.message()
                    + " " + t.notes() + (t.outcome() == null ? "" : " / " + t.outcome().message()));
        }
        taps++;
    }

    private void topUp(Rider r, long amount, LocalDateTime at) {
        BusCardClient c = r.card.insertInto(kiosk);
        WalletResult w = kiosk.kiosk.topUp(c, String.valueOf(amount), PIN, at);
        requireAccepted(r, w, "nạp tiền");
        r.card.eject();
        r.last = at;
        topUps++;
    }

    private void buyPass(Rider r, PassType type, int routeId, LocalDateTime at) {
        BusCardClient c = r.card.insertInto(kiosk);
        PassPlan plan = kiosk.kiosk.planPass(c, type, type == PassType.INTERLINE ? null : routeId, at.toLocalDate());
        WalletResult w = kiosk.kiosk.buyPass(c, plan, false, PIN, at);
        requireAccepted(r, w, "mua vé tháng");
        r.card.eject();
        r.last = at;
        passes++;
    }

    private static void requireAccepted(Rider r, WalletResult w, String what) {
        if (w.outcome() == null || w.outcome().status() != Status.ACCEPTED) {
            throw new IllegalStateException(r.person().cardId() + " " + what + " không được Backend chấp nhận: "
                    + (w.outcome() == null ? "không có kết quả" : w.outcome().message()));
        }
    }

    // ================================================================== admin actions after the week

    private void finish(Rider r) {
        String id = r.person().cardId();
        switch (r.person().ending()) {
            case LOCK -> {
                admin.admin.lock(id, "Tạm khóa theo yêu cầu kiểm tra");
                BusCardClient c = r.card.insertInto(admin);
                admin.admin.applyStatusToChip(c);
                r.card.eject();
                System.out.println("  " + id + ": đã khóa (cả Backend và chip)");
            }
            case LOST -> {
                admin.admin.reportLost(id, "Hành khách báo mất thẻ");
                System.out.println("  " + id + ": báo mất, chip vẫn hoạt động cho tới khi quẹt ở máy trên xe");
            }
            case BLACKLIST -> {
                admin.backend.addToBlacklist(id, "Nghi thẻ bị sao chép");
                System.out.println("  " + id + ": đưa vào danh sách đen");
            }
            case NONE -> {
            }
        }
    }

    // ================================================================== verification

    private int verify(List<Rider> riders) {
        LocalDate from = today.minusDays(DAYS - 1L);
        Page<Tx> anomalies = admin.backend.transactions(null, null, from.minusDays(1), today, true, 0, 50);
        Summary sum = admin.backend.summary(from, today);
        System.out.println("== Kết quả ==");
        System.out.printf("  %d lượt quẹt, %d lần nạp tiền, %d vé tháng%n", taps, topUps, passes);
        System.out.printf("  Báo cáo %s → %s: %d lượt đi (%d bằng vé tháng), doanh thu vé lượt %s, vé tháng %s, nạp %s%n",
                from, today, sum.rides(), sum.passRides(), Money.format(sum.fareRevenue()),
                Money.format(sum.passRevenue()), Money.format(sum.topUpTotal()));
        System.out.printf("  %d thẻ hoạt động, %d thẻ trong danh sách đen%n", sum.activeCards(), sum.blacklistedCards());
        for (Rider r : riders) {
            if (r.person().slot().startsWith("slot_")) {
                CardInfo info = r.card.insertInto(admin).getInfo();
                r.card.eject();
                System.out.printf("  %s: %s %s, số dư %s, PIN %s%n", r.person().slot(), r.person().cardId(),
                        r.person().name(), Money.format(info.balance()), PIN);
            }
        }
        System.out.println("  slot_3: để trống (phát hành trực tiếp cho \"Lê Thu Hà\")");
        if (anomalies.total() > 0 || sum.anomalies() > 0) {
            System.err.println("BẤT THƯỜNG KHI ĐỐI SOÁT: " + Math.max(anomalies.total(), sum.anomalies()));
            anomalies.items().forEach(t -> System.err.println("  " + t.cardId() + " #" + t.txCounter() + " "
                    + t.txType() + " " + t.txTime() + " → " + t.anomaly()));
            return 1;
        }
        System.out.println("  Đối soát: 0 bất thường");
        return 0;
    }

    // ================================================================== helpers

    private Route route(int id) {
        Route r = terminal.routes.find(id);
        if (r == null) {
            throw new IllegalStateException("Thiếu tuyến " + id + " (RouteSeeder của Backend)");
        }
        return r;
    }

    private static void login(AppContext machine, String user) {
        String password = System.getenv("BUSCARD_" + user.toUpperCase() + "_PASSWORD");
        machine.backend.login(user, password == null || password.isBlank() ? user + "123" : password);
    }

    /** A small portrait: initials on a colour that depends on the category, well under the chip's photo limit. */
    static byte[] photo(String name, Category category) {
        Color bg = switch (category) {
            case NORMAL -> new Color(52, 101, 164);
            case STUDENT -> new Color(46, 139, 87);
            case ELDERLY -> new Color(180, 110, 40);
            case DISABLED -> new Color(128, 70, 150);
        };
        String[] parts = name.trim().split("\\s+");
        String initials = (parts[0].substring(0, 1) + parts[parts.length - 1].substring(0, 1)).toUpperCase();
        BufferedImage img = new BufferedImage(90, 120, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = img.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        g.setColor(bg);
        g.fillRect(0, 0, 90, 120);
        g.setColor(bg.brighter());
        g.fillOval(25, 18, 40, 40);
        g.fillRoundRect(12, 64, 66, 70, 30, 30);
        g.setColor(Color.WHITE);
        g.setFont(new Font(Font.SANS_SERIF, Font.BOLD, 22));
        int w = g.getFontMetrics().stringWidth(initials);
        g.drawString(initials, (90 - w) / 2, 104);
        g.dispose();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try {
            if (!ImageIO.write(img, "jpg", out)) {
                throw new IllegalStateException("không có bộ ghi JPEG");
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return out.toByteArray();
    }

    private void close() {
        for (AppContext c : new AppContext[] {terminal, kiosk, admin}) {
            try {
                c.backend.logout();
            } catch (RuntimeException ignored) {
                // the backend may already be gone; nothing to undo
            }
            c.close();
        }
    }

    /** One simulated card under {@code cardsDir/slot}; moving it to a machine starts a new card session there. */
    static final class SimCard {
        private final Path cardsDir;
        private final String slot;
        private CardSlotManager reader;

        SimCard(Path cardsDir, String slot) {
            this.cardsDir = cardsDir;
            this.slot = slot;
        }

        BusCardClient insertInto(AppContext machine) {
            eject();
            reader = new CardSlotManager(cardsDir);
            reader.addListener(machine.workspace);
            reader.insertSavedSimulatedCard(slot);
            return reader.getClient();
        }

        void eject() {
            if (reader != null) {
                reader.refreshCardInfo(); // keeps the slot preview (card_meta.properties) up to date
                reader.eject();
                reader = null;
            }
        }
    }
}
