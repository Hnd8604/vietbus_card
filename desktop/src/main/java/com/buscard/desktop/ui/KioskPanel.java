package com.buscard.desktop.ui;

import com.buscard.common.CardConstants.CardState;
import com.buscard.common.CardConstants.PassType;
import com.buscard.common.PassengerProfile;
import com.buscard.desktop.AppContext;
import com.buscard.desktop.net.Api.PortalAccount;
import com.buscard.desktop.net.Api.Route;
import com.buscard.desktop.net.Api.Trip;
import com.buscard.desktop.service.Errors;
import com.buscard.desktop.service.Inputs;
import com.buscard.desktop.service.KioskService;
import com.buscard.desktop.service.KioskService.PassPlan;
import com.buscard.desktop.service.KioskService.WalletResult;
import com.buscard.desktop.service.Labels;
import com.buscard.desktop.service.Money;
import com.buscard.desktop.service.TerminalService;
import com.buscard.desktop.service.TransactionService.Status;
import com.buscard.desktop.util.PhotoUtils;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Font;
import java.awt.GridLayout;
import java.io.File;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.DefaultListCellRenderer;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JPasswordField;
import javax.swing.JPanel;
import javax.swing.JTabbedPane;
import javax.swing.JTextField;

/** Máy bán vé: ví, vé tháng, hồ sơ và lịch sử của thẻ đang cắm. */
public final class KioskPanel extends CardPanel {

    /** Một dòng của bảng lịch sử: đã chấp nhận, đang chờ, hoặc một chuyến đi. */
    private record Line(String time, String type, long amount, Long balance, String place, String state) {
    }

    private final SmartCardVisualPanel visual = new SmartCardVisualPanel();
    private final JLabel balance = new JLabel("-");
    private final JLabel lowBalance = new JLabel("Số dư thấp, vui lòng nạp thêm tiền");
    private final JLabel passState = UiTheme.muted("Vé tháng: -");

    private final JTextField amount = new JTextField("100000", 12);
    private final JButton topUp = UiTheme.primary("Nạp tiền vào thẻ", this::onTopUp);
    private final JComboBox<PassType> passType = new JComboBox<>(
            new PassType[] {PassType.SINGLE_ROUTE, PassType.INTERLINE});
    private final JComboBox<Route> passRoute = new JComboBox<>();
    private final JLabel passPrice = new JLabel("-");
    private final JLabel passNote = UiTheme.muted(" ");
    private final JButton buyPass = UiTheme.primary("Mua / gia hạn vé tháng", this::onBuyPass);
    private final JButton changePin = UiTheme.button("Đổi mã PIN", this::onChangePin);

    private final JButton unlock = UiTheme.primary("Nhập PIN để xem hồ sơ", this::onUnlock);
    private final JTextField fullName = new JTextField(18);
    private final JTextField dob = new JTextField(12);
    private final JTextField phone = new JTextField(12);
    private final JTextField category = new JTextField(12);
    private final PhotoBox photo = new PhotoBox();
    private final JButton choosePhoto = UiTheme.button("Chọn ảnh...", this::onChoosePhoto);
    private final JButton saveProfile = UiTheme.primary("Lưu hồ sơ (mã hóa AES trên thẻ)", this::onSaveProfile);

    private final JButton loadHistory = UiTheme.primary("Nhập PIN để xem lịch sử", this::onHistory);
    private final DataTable<Line> transactions = new DataTable<>(List.of(
            DataTable.text("Thời gian", 130, Line::time), DataTable.text("Giao dịch", 100, Line::type),
            DataTable.number("Số tiền", 90, l -> Money.format(l.amount())),
            DataTable.number("Số dư sau", 90, l -> l.balance() == null ? "" : Money.format(l.balance())),
            DataTable.text("Tuyến / trạm", 120, Line::place), DataTable.text("Trạng thái", 120, Line::state)));
    private final DataTable<Trip> trips = new DataTable<>(TripPanel.columns(false));
    private int quoteTicket;

    private final JButton openAccount = UiTheme.primary("Nhập PIN để mở", this::onOpenAccount);
    private final JLabel accountState = UiTheme.muted("Nhập PIN của thẻ để xem tài khoản hành khách");
    private final JTextField accountUser = new JTextField(18);
    private final JPasswordField accountPassword = new JPasswordField(18);
    private final JPasswordField accountAgain = new JPasswordField(18);
    private final JButton createAccount = UiTheme.primary("Tạo tài khoản", this::onCreateAccount);
    private final JButton resetAccount = UiTheme.button("Đặt lại mật khẩu", this::onResetAccount);
    /** Tài khoản của thẻ đang cắm sau khi đã nhập PIN; null là chưa biết hoặc chưa có. */
    private PortalAccount account;
    private boolean accountKnown;

    public KioskPanel(AppContext app) {
        super(app);
        UiTheme.screen(this);
        add(left(), BorderLayout.WEST);

        JTabbedPane tabs = new JTabbedPane();
        tabs.addTab("Nạp tiền và vé tháng", walletTab());
        tabs.addTab("Hồ sơ hành khách", profileTab());
        tabs.addTab("Lịch sử giao dịch", historyTab());
        tabs.addTab("Tài khoản hành khách", accountTab());
        add(tabs, BorderLayout.CENTER);

        passType.setRenderer(new DefaultListCellRenderer() {
            @Override
            public Component getListCellRendererComponent(JList<?> list, Object value, int index, boolean selected,
                                                          boolean focus) {
                return super.getListCellRendererComponent(list, Labels.passType((PassType) value), index, selected,
                        focus);
            }
        });
        passType.addActionListener(e -> quotePass());
        passRoute.addActionListener(e -> quotePass());
        category.setEditable(false);
        cardChanged(true);
    }

    private JPanel left() {
        JPanel column = new JPanel();
        column.setOpaque(false);
        column.setLayout(new BoxLayout(column, BoxLayout.Y_AXIS));
                JPanel preview = new JPanel(new BorderLayout());
        preview.add(visual, BorderLayout.NORTH);
        column.add(UiTheme.createSectionCard("Thẻ đang cắm", preview));
        column.add(Box.createVerticalStrut(12));

        JPanel wallet = new JPanel(new GridLayout(0, 1, 0, 6));
        balance.setFont(UiTheme.font(Font.BOLD, 26));
        wallet.add(balance);
        lowBalance.setOpaque(true);
        lowBalance.setBackground(UiTheme.WARNING_BG);
        lowBalance.setForeground(UiTheme.WARNING);
        lowBalance.setFont(UiTheme.font(Font.BOLD, 13));
        lowBalance.setBorder(BorderFactory.createEmptyBorder(6, 8, 6, 8));
        wallet.add(lowBalance);
        wallet.add(passState);
        wallet.add(changePin);
        column.add(UiTheme.createSectionCard("Số dư", wallet));
        return UiTheme.side(column, 350);
    }

    private JPanel walletTab() {
        JPanel top = new JPanel(new BorderLayout(0, 8));
        JPanel quick = UiTheme.row();
        for (long a : new long[] {50_000, 100_000, 200_000, 500_000}) {
            quick.add(UiTheme.button(Money.number(a), () -> amount.setText(String.valueOf(a))));
        }
        top.add(UiTheme.form("Số tiền (đ):", amount, "Chọn nhanh:", quick), BorderLayout.CENTER);
        top.add(topUp, BorderLayout.SOUTH);

        passPrice.setFont(UiTheme.font(Font.BOLD, 18));
        passPrice.setForeground(UiTheme.PRIMARY_DARK);
        JPanel pass = new JPanel(new BorderLayout(0, 8));
        pass.add(UiTheme.form("Loại vé:", passType, "Tuyến:", passRoute, "Giá (Backend báo):", passPrice,
                "Thời hạn:", passNote), BorderLayout.CENTER);
        pass.add(buyPass, BorderLayout.SOUTH);

        JPanel stack = new JPanel();
        stack.setLayout(new BoxLayout(stack, BoxLayout.Y_AXIS));
        stack.setOpaque(false);
        stack.add(UiTheme.createSectionCard("Nạp tiền ví điện tử", top));
        stack.add(Box.createVerticalStrut(12));
        stack.add(UiTheme.createSectionCard("Vé tháng (30 ngày)", pass));
        JPanel tab = new JPanel(new BorderLayout());
        tab.setBorder(BorderFactory.createEmptyBorder(12, 4, 4, 4));
        tab.add(stack, BorderLayout.NORTH);
        return tab;
    }

    private JPanel profileTab() {
        JPanel body = new JPanel(new BorderLayout(16, 10));
        body.add(UiTheme.row(unlock), BorderLayout.NORTH);
        body.add(UiTheme.form("Họ và tên:", fullName, "Ngày sinh (YYYY-MM-DD):", dob, "Số điện thoại:", phone,
                "Đối tượng:", category), BorderLayout.CENTER);
        JPanel photoSide = new JPanel(new BorderLayout(0, 6));
        photoSide.setOpaque(false);
        photoSide.add(photo, BorderLayout.CENTER);
        photoSide.add(choosePhoto, BorderLayout.SOUTH);
        body.add(photoSide, BorderLayout.EAST);
        body.add(UiTheme.row(saveProfile), BorderLayout.SOUTH);
        JPanel tab = new JPanel(new BorderLayout());
        tab.setBorder(BorderFactory.createEmptyBorder(12, 4, 4, 4));
        tab.add(UiTheme.createSectionCard("Hồ sơ hành khách trên thẻ", body), BorderLayout.NORTH);
        return tab;
    }

    private JPanel historyTab() {
        JPanel tab = new JPanel(new BorderLayout(0, 8));
        tab.setBorder(BorderFactory.createEmptyBorder(12, 4, 4, 4));
        tab.add(UiTheme.row(loadHistory), BorderLayout.NORTH);
        JPanel tables = new JPanel(new GridLayout(2, 1, 0, 10));
        tables.setOpaque(false);
        tables.add(UiTheme.createSectionCard("Giao dịch", transactions));
        tables.add(UiTheme.createSectionCard("Chuyến đi", trips));
        tab.add(tables, BorderLayout.CENTER);
        return tab;
    }

    private JPanel accountTab() {
        JPanel body = new JPanel(new BorderLayout(0, 10));
        body.add(UiTheme.row(openAccount, accountState), BorderLayout.NORTH);
        body.add(UiTheme.form("Tên đăng nhập:", accountUser, "Mật khẩu (ít nhất 8 ký tự):", accountPassword,
                "Nhập lại mật khẩu:", accountAgain), BorderLayout.CENTER);
        JPanel south = new JPanel(new BorderLayout(0, 6));
        south.setOpaque(false);
        south.add(UiTheme.row(createAccount, resetAccount), BorderLayout.NORTH);
        south.add(UiTheme.muted("<html>Hành khách tự nhập tên đăng nhập và mật khẩu. Với tài khoản này, hành "
                + "khách xem số dư, lịch sử chuyến đi và tự báo mất thẻ; nạp tiền và mua vé vẫn cần thẻ và PIN."
                + "</html>"), BorderLayout.CENTER);
        body.add(south, BorderLayout.SOUTH);
        JPanel tab = new JPanel(new BorderLayout());
        tab.setBorder(BorderFactory.createEmptyBorder(12, 4, 4, 4));
        tab.add(UiTheme.createSectionCard("Tài khoản cổng hành khách", body), BorderLayout.NORTH);
        return tab;
    }

    // ------------------------------------------------------------------ dữ liệu

    public void showRoutes(List<Route> routes) {
        Route selected = (Route) passRoute.getSelectedItem();
        passRoute.removeAllItems();
        routes.forEach(passRoute::addItem);
        if (selected != null) {
            routes.stream().filter(r -> r.routeId() == selected.routeId()).findFirst()
                    .ifPresent(passRoute::setSelectedItem);
        }
    }

    private Integer selectedRoute() {
        Route r = (Route) passRoute.getSelectedItem();
        return r == null || passType.getSelectedItem() == PassType.INTERLINE ? null : Integer.valueOf(r.routeId());
    }

    /** Hỏi giá và thời hạn sau khi mua; chỉ hiển thị câu trả lời cho câu hỏi mới nhất. */
    private void quotePass() {
        PassType type = (PassType) passType.getSelectedItem();
        passRoute.setEnabled(type == PassType.SINGLE_ROUTE);
        int ticket = ++quoteTicket;
        passPrice.setText("-");
        passNote.setText(" ");
        Integer routeId = selectedRoute();
        if (card == null || card.state() != CardState.ACTIVE || type == PassType.SINGLE_ROUTE && routeId == null) {
            return;
        }
        Async.card(this, () -> app.slots.getClient() == null ? null
                : app.kiosk.planPass(app.slots.getClient(), type, routeId, LocalDate.now()), plan -> {
            if (ticket == quoteTicket && plan != null) {
                passPrice.setText(Money.format(plan.price()));
                passNote.setText((plan.extension() ? "Cộng dồn, đến " : "Từ hôm nay, đến ") + plan.newExpiry()
                        + (plan.needsConfirmation() ? " (thay vé hiện có)" : ""));
            }
        }, t -> {
            if (ticket == quoteTicket) {
                passNote.setText(Errors.describe(t));
            }
        });
    }

    @Override
    protected void cardChanged(boolean newCard) {
        boolean active = card != null && card.state() == CardState.ACTIVE;
        topUp.setEnabled(active);
        buyPass.setEnabled(active);
        changePin.setEnabled(active);
        unlock.setEnabled(active);
        loadHistory.setEnabled(active);
        boolean issued = card != null && card.state() != CardState.INSTALLED;
        balance.setText(issued ? Money.format(card.balance()) : "-");
        lowBalance.setVisible(card != null && KioskService.isLow(card));
        passState.setText("Vé tháng: " + (issued
                ? Labels.pass(card.passType(), card.passRoute(), card.passExpiry()) : "-"));
        if (newCard) {
            transactions.show(List.of());
            trips.show(List.of());
            quotePass();
            account = null;
            accountKnown = false;
            accountPassword.setText("");
            accountAgain.setText("");
        }
        openAccount.setEnabled(active);
        showAccount();
        showWorkspace();
        if (card == null) {
            visual.clearCard();
        } else {
            visual.setCardData(app.slots.getActiveCardName(), card, app.workspace.profile());
        }
    }

    private void showWorkspace() {
        boolean open = card != null && app.workspace.isOpenFor(card.cardId());
        PassengerProfile p = open ? app.workspace.profile() : null;
        fullName.setText(p == null ? "" : p.fullName());
        dob.setText(p == null || p.dateOfBirth() == null ? "" : p.dateOfBirth().toString());
        phone.setText(p == null ? "" : p.phone());
        category.setText(card == null || !open ? "" : card.category().label);
        photo.show(open ? app.workspace.photo() : null);
        for (JTextField f : new JTextField[] {fullName, dob, phone}) {
            f.setEnabled(open);
        }
        choosePhoto.setEnabled(open);
        saveProfile.setEnabled(open);
    }

    // ------------------------------------------------------------------ thao tác

    private void onTopUp() {
        String text = amount.getText();
        try {
            long value = Inputs.topUpAmount(text);
            String pin = Dialogs.pin(this, "Nhập PIN để nạp " + Money.format(value));
            if (pin != null) {
                withCard(c -> app.kiosk.topUp(c, text, pin, LocalDateTime.now()), r -> showWallet("Nạp tiền", r));
            }
        } catch (RuntimeException e) {
            Dialogs.error(this, Errors.describe(e));
        }
    }

    private void onBuyPass() {
        PassType type = (PassType) passType.getSelectedItem();
        Integer routeId = selectedRoute();
        withCard(c -> app.kiosk.planPass(c, type, routeId, LocalDate.now()), this::confirmPass);
    }

    private void confirmPass(PassPlan plan) {
        if (plan.needsConfirmation() && !Dialogs.confirm(this, "Thẻ đang có vé tháng "
                + Labels.pass(plan.currentType(), plan.currentRoute(), plan.currentExpiry())
                + ".\nVé mới tính từ hôm nay, thời hạn còn lại của vé cũ sẽ MẤT. Tiếp tục?")) {
            return;
        }
        String pin = Dialogs.pin(this, "Vé " + Labels.pass(plan.type(), plan.routeId(), plan.newExpiry()) + "\nGiá "
                + Money.format(plan.price()) + ". Nhập PIN để thanh toán");
        if (pin != null) {
            withCard(c -> app.kiosk.buyPass(c, plan, true, pin, LocalDateTime.now()), r -> {
                showWallet("Mua vé tháng", r);
                quotePass();
            });
        }
    }

    private void showWallet(String what, WalletResult r) {
        String text = what + " thành công. Số dư: " + Money.format(r.tx().balanceAfter())
                + (r.lowBalance() ? "\nSố dư dưới " + Money.format(TerminalService.LOW_BALANCE)
                        + ", nên nạp thêm." : "");
        if (r.outcome().status() == Status.ACCEPTED) {
            Dialogs.info(this, text);
        } else {
            Dialogs.warn(this, r.outcome().message());
        }
    }

    private void onChangePin() {
        String oldPin = Dialogs.pin(this, "Nhập PIN hiện tại");
        String newPin = oldPin == null ? null : Dialogs.pin(this, "Nhập PIN mới (4-8 chữ số)");
        String again = newPin == null ? null : Dialogs.pin(this, "Nhập lại PIN mới");
        if (again == null) {
            return;
        }
        if (!again.equals(newPin)) {
            Dialogs.error(this, "Hai lần nhập PIN mới không giống nhau");
            return;
        }
        withCard(c -> {
            app.kiosk.changePin(c, oldPin, newPin);
            return null;
        }, done -> Dialogs.info(this, "Đã đổi mã PIN"));
    }

    private void unlockThen(Runnable next) {
        String pin = Dialogs.pin(this, "Nhập mã PIN của thẻ");
        if (pin != null) {
            withCard(c -> {
                app.kiosk.verifyPin(c, pin);
                app.profiles.reload(c);
                return null;
            }, done -> {
                cardChanged(false);
                next.run();
            });
        }
    }

    private void onUnlock() {
        unlockThen(() -> { });
    }

    private void onChoosePhoto() {
        File file = photo.chooseFile();
        if (file != null) {
            Async.card(this, () -> {
                app.workspace.choosePhoto(PhotoUtils.preparePhotoForCard(file));
                return null;
            }, done -> photo.show(app.workspace.photo()));
        }
    }

    private void onSaveProfile() {
        try {
            PassengerProfile edited = Inputs.profile(fullName.getText(), dob.getText(), phone.getText(),
                    card.category());
            withCard(c -> {
                app.profiles.save(c, edited);
                return null;
            }, done -> Dialogs.info(this, "Đã lưu hồ sơ lên thẻ và Backend"));
        } catch (RuntimeException e) {
            Dialogs.error(this, Errors.describe(e));
        }
    }

    private void onHistory() {
        if (card != null && app.workspace.isOpenFor(card.cardId())) {
            fetchHistory();
        } else {
            unlockThen(this::fetchHistory);
        }
    }

    /** Phạm vi package cho công cụ chụp màn hình. */
    void fetchHistory() {
        withCard(app.kiosk::history, h -> {
            List<Line> lines = new ArrayList<>();
            h.pending().forEach(p -> lines.add(new Line(Labels.time(p.queuedAt().withNano(0).toString()),
                    Labels.code(p.txType()), p.amount(), null, place(p.routeId(), p.stationId()), "Chờ đồng bộ")));
            h.transactions().forEach(t -> lines.add(new Line(Labels.time(t.txTime()), Labels.code(t.txType()),
                    t.amount(), t.balanceAfter(), place(t.routeId(), t.stationId()),
                    t.verified() ? "Đã đối soát" : "Chữ ký sai")));
            transactions.show(lines);
            trips.show(h.trips());
        });
    }

    // ------------------------------------------------------------------ tài khoản hành khách

    private void showAccount() {
        boolean open = card != null && app.workspace.isOpenFor(card.cardId()) && accountKnown;
        if (!open) {
            accountState.setText("Nhập PIN của thẻ để xem tài khoản hành khách");
        } else if (account == null) {
            accountState.setText("Hành khách chưa có tài khoản");
        } else {
            accountState.setText("Tài khoản: " + account.username() + (account.enabled() ? "" : " (đã bị khóa)"));
        }
        accountUser.setEnabled(open && account == null);
        if (open && account != null) {
            accountUser.setText(account.username());
        }
        accountPassword.setEnabled(open);
        accountAgain.setEnabled(open);
        createAccount.setEnabled(open && account == null);
        resetAccount.setEnabled(open && account != null);
    }

    private void onOpenAccount() {
        if (card != null && app.workspace.isOpenFor(card.cardId())) {
            loadAccount();
        } else {
            unlockThen(this::loadAccount);
        }
    }

    private void loadAccount() {
        withCard(app.kiosk::portalAccount, found -> {
            account = found;
            accountKnown = true;
            if (found == null) {
                accountUser.setText("");
            }
            showAccount();
        });
    }

    private void onCreateAccount() {
        String user = accountUser.getText();
        String pw = new String(accountPassword.getPassword());
        String again = new String(accountAgain.getPassword());
        withCard(c -> app.kiosk.createPortalAccount(c, user, pw, again), created -> {
            account = created;
            accountPassword.setText("");
            accountAgain.setText("");
            showAccount();
            Dialogs.info(this, "Đã tạo tài khoản " + created.username()
                    + ". Hành khách đăng nhập ứng dụng bằng tên và mật khẩu vừa nhập.");
        });
    }

    private void onResetAccount() {
        String pw = new String(accountPassword.getPassword());
        String again = new String(accountAgain.getPassword());
        withCard(c -> app.kiosk.resetPortalPassword(c, pw, again), updated -> {
            account = updated;
            accountPassword.setText("");
            accountAgain.setText("");
            showAccount();
            Dialogs.info(this, "Đã đặt lại mật khẩu cho " + updated.username()
                    + ". Các phiên đăng nhập cũ của tài khoản đã bị đăng xuất.");
        });
    }

    static String place(int route, int station) {
        return route == 0 ? "" : "Tuyến " + route + (station == 0 ? "" : " / " + station);
    }
}
