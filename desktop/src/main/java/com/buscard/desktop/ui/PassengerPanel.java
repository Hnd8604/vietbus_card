package com.buscard.desktop.ui;

import com.buscard.common.CardConstants.Category;
import com.buscard.common.PassengerProfile;
import com.buscard.desktop.AppContext;
import com.buscard.desktop.net.Api.Card;
import com.buscard.desktop.net.Api.Page;
import com.buscard.desktop.net.Api.Passenger;
import com.buscard.desktop.service.AdminService;
import com.buscard.desktop.service.Errors;
import com.buscard.desktop.service.Inputs;
import com.buscard.desktop.service.Labels;
import com.buscard.desktop.service.Money;
import com.buscard.desktop.util.PhotoUtils;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Dimension;
import java.io.File;
import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;
import javax.swing.BorderFactory;
import javax.swing.DefaultListCellRenderer;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JTabbedPane;
import javax.swing.JTextField;

/** Hồ sơ hành khách và mọi thẻ đã phát hành; thao tác thẻ ở đây không cần thẻ vật lý. */
public final class PassengerPanel extends JPanel {

    /** Một quyết định trạng thái thẻ của {@link AdminService}. */
    private interface CardAction {
        Card run(String cardId, String reason);
    }

    private static final String[] STATUSES = {"", "NOT_ACTIVATED", "ACTIVE", "EXPIRED", "LOCKED", "LOST", "REVOKED",
        "REPLACED"};

    private final AppContext app;
    private final Consumer<String> onReissue;

    private final JTextField query = new JTextField(16);
    private final DataTable<Passenger> passengers = new DataTable<>(List.of(
            DataTable.number("Mã", 40, Passenger::id), DataTable.text("Họ tên", 180, Passenger::fullName),
            DataTable.text("Ngày sinh", 90, Passenger::dateOfBirth), DataTable.text("Điện thoại", 100,
                    Passenger::phone), DataTable.text("Đối tượng", 130, p -> p.category().label),
            DataTable.text("Ảnh", 40, p -> p.hasPhoto() ? "Có" : "")));
    private final JTextField fullName = new JTextField(16);
    private final JTextField dob = new JTextField(10);
    private final JTextField phone = new JTextField(10);
    private final JComboBox<Category> category = new JComboBox<>(Category.values());
    private final PhotoBox photo = new PhotoBox();
    private final JButton save = UiTheme.primary("Thêm hành khách", this::onSave);
    private Passenger editing;
    private byte[] newPhoto;

    private final JTextField cardQuery = new JTextField(14);
    private final JComboBox<String> status = new JComboBox<>(STATUSES);
    private final DataTable<Card> cards = new DataTable<>(List.of(
            DataTable.text("Mã thẻ", 125, Card::cardId), DataTable.text("Hành khách", 140, Card::passengerName),
            DataTable.text("Đối tượng", 125, c -> c.category() == null ? "" : c.category().label),
            DataTable.text("Trạng thái", 95, c -> Labels.code(c.status())),
            DataTable.text("DS đen", 50, c -> c.blacklisted() ? "Có" : ""),
            DataTable.number("Số dư", 85, c -> Money.format(c.balance())),
            DataTable.text("Vé tháng", 175, c -> Labels.pass(c.passType(), c.passRoute(), c.passExpiry())),
            DataTable.text("Hạn thẻ", 80, Card::cardExpiry),
            DataTable.text("Ghi chú", 110, c -> c.pendingTransfer() > 0
                    ? "Chờ chuyển " + Money.format(c.pendingTransfer())
                    : c.replacedBy() != null ? "Thay bằng " + c.replacedBy() : c.statusReason())));

    /** {@code onReissue} nhận id của thẻ cần thay. */
    public PassengerPanel(AppContext app, Consumer<String> onReissue) {
        this.app = app;
        this.onReissue = onReissue;
        UiTheme.screen(this);
        passengers.paged(this::loadPassengers);
        cards.paged(this::loadCards);
        passengers.onSelect(this::edit);
        category.setRenderer(AdminCardPanel.categoryRenderer());
        status.setRenderer(new DefaultListCellRenderer() {
            @Override
            public Component getListCellRendererComponent(JList<?> list, Object value, int index, boolean selected,
                                                          boolean focus) {
                return super.getListCellRendererComponent(list, "".equals(value) ? "Mọi trạng thái"
                        : Labels.code((String) value), index, selected, focus);
            }
        });
        query.addActionListener(e -> passengers.firstPage());
        cardQuery.addActionListener(e -> cards.firstPage());

        JTabbedPane tabs = new JTabbedPane();
        tabs.addTab("Hành khách", passengerTab());
        tabs.addTab("Thẻ đã phát hành", cardTab());
        add(tabs, BorderLayout.CENTER);
        edit(null);
    }

    private JPanel passengerTab() {
        JPanel list = new JPanel(new BorderLayout(0, 8));
        list.add(UiTheme.row(new JLabel("Tên, điện thoại:"), query, UiTheme.primary("Tìm", passengers::firstPage)),
                BorderLayout.NORTH);
        list.add(passengers, BorderLayout.CENTER);

        JPanel form = new JPanel(new BorderLayout(0, 10));
        JPanel photoBox = UiTheme.row(photo, UiTheme.button("Chọn ảnh...", this::onPhoto));
        form.add(UiTheme.form("Họ tên:", fullName, "Ngày sinh:", dob, "Điện thoại:", phone, "Đối tượng:", category,
                "Ảnh:", photoBox), BorderLayout.NORTH);
        form.add(UiTheme.row(save, UiTheme.button("Nhập mới", () -> edit(null))), BorderLayout.SOUTH);
        JPanel side = UiTheme.createSectionCard("Đăng ký / sửa hành khách", form);
        side.setPreferredSize(new Dimension(370, 100));

        JPanel tab = new JPanel(new BorderLayout(12, 0));
        tab.setBorder(BorderFactory.createEmptyBorder(12, 4, 4, 4));
        tab.add(UiTheme.createSectionCard("Danh sách hành khách", list), BorderLayout.CENTER);
        tab.add(side, BorderLayout.EAST);
        return tab;
    }

    private JPanel cardTab() {
        JPanel body = new JPanel(new BorderLayout(0, 8));
        body.add(UiTheme.row(new JLabel("Mã thẻ, hành khách:"), cardQuery, status,
                UiTheme.primary("Tìm", cards::firstPage)), BorderLayout.NORTH);
        body.add(cards, BorderLayout.CENTER);
        body.add(UiTheme.row(
                UiTheme.button("Khóa", () -> onAction("Khóa thẻ", app.admin::lock)),
                UiTheme.button("Mở khóa", () -> onAction("Mở khóa thẻ", app.admin::unlock)),
                UiTheme.danger("Báo mất", () -> onAction("Báo mất thẻ", app.admin::reportLost)),
                UiTheme.button("Hủy báo mất", () -> onAction("Hủy báo mất thẻ", app.admin::cancelLost)),
                UiTheme.danger("Thu hồi", () -> onAction("Thu hồi vĩnh viễn thẻ", app.admin::revoke)),
                UiTheme.button("Cấp lại...", this::onReissueClicked),
                UiTheme.button("Gắn hành khách...", this::onLink)), BorderLayout.SOUTH);
        JPanel tab = new JPanel(new BorderLayout());
        tab.setBorder(BorderFactory.createEmptyBorder(12, 4, 4, 4));
        tab.add(UiTheme.createSectionCard("Thẻ (không cần cắm thẻ để thao tác)", body), BorderLayout.CENTER);
        return tab;
    }

    public void load() {
        loadPassengers();
        loadCards();
    }

    private void loadPassengers() {
        String q = query.getText().trim();
        int page = passengers.page();
        Async.net(this, () -> app.backend.passengers(q, page, DataTable.PAGE_SIZE),
                (Page<Passenger> p) -> passengers.show(p.items(), p.total()));
    }

    private void loadCards() {
        String q = cardQuery.getText().trim();
        String s = (String) status.getSelectedItem();
        int page = cards.page();
        Async.net(this, () -> app.backend.cards(q, s, page, DataTable.PAGE_SIZE),
                (Page<Card> p) -> cards.show(p.items(), p.total()));
    }

    private void edit(Passenger p) {
        editing = p;
        newPhoto = null;
        fullName.setText(p == null ? "" : p.fullName());
        dob.setText(p == null ? "" : String.valueOf(p.dateOfBirth()));
        phone.setText(p == null ? "" : p.phone());
        category.setSelectedItem(p == null ? Category.NORMAL : p.category());
        save.setText(p == null ? "Thêm hành khách" : "Lưu thay đổi");
        photo.show(null);
        if (p != null && p.hasPhoto()) {
            Async.net(this, () -> app.backend.photo(p.id()), bytes -> {
                if (editing == p && newPhoto == null) {
                    photo.show(bytes);
                }
            });
        }
    }

    private void onPhoto() {
        Passenger target = editing;
        File file = photo.chooseFile();
        if (file != null) {
            Async.net(this, () -> PhotoUtils.preparePhotoForCard(file), bytes -> {
                if (Objects.equals(editing, target)) {
                    newPhoto = bytes;
                    photo.show(bytes);
                }
            });
        }
    }

    private void onSave() {
        try {
            PassengerProfile data = Inputs.profile(fullName.getText(), dob.getText(), phone.getText(),
                    (Category) category.getSelectedItem());
            if (editing != null && editing.category() != data.category() && !Dialogs.confirm(this,
                    "Đổi đối tượng ở hồ sơ chưa đổi trên chip. Dùng 'Đổi đối tượng ưu tiên' ở tab Quản trị thẻ "
                            + "khi có thẻ để chip tính giá đúng. Vẫn lưu hồ sơ?")) {
                return;
            }
            Long id = editing == null ? null : editing.id();
            byte[] picture = newPhoto;
            Async.net(this, () -> app.admin.savePassenger(id, data, picture), saved -> {
                edit(null);
                loadPassengers();
                Dialogs.info(this, "Đã lưu hành khách " + saved.fullName() + " (#" + saved.id() + ")");
            });
        } catch (RuntimeException e) {
            Dialogs.error(this, Errors.describe(e));
        }
    }

    private void onAction(String what, CardAction action) {
        Card c = cards.selected();
        if (c == null) {
            Dialogs.error(this, "Hãy chọn một thẻ trong danh sách");
            return;
        }
        String reason = Dialogs.text(this, what + " " + c.cardId() + ". Nhập lý do", "");
        if (reason == null) {
            return;
        }
        // Luồng thẻ: nếu chính thẻ này đang ở trong khe thì chip của nó cũng được cập nhật.
        Async.card(this, () -> {
            Card updated = action.run(c.cardId(), reason);
            String note = "";
            if (app.slots.isCardInserted() && c.cardId().equals(app.slots.getClient().getInfo().cardId())) {
                try {
                    note = ". " + app.admin.applyStatusToChip(app.slots.getClient());
                } catch (RuntimeException e) {
                    note = ". Chưa cập nhật được chip: " + Errors.describe(e);
                }
                app.slots.refreshCardInfo();
            }
            return "Thẻ " + updated.cardId() + ": " + Labels.code(updated.status()) + note;
        }, message -> {
            loadCards();
            Dialogs.info(this, message);
        });
    }

    private void onLink() {
        Card c = cards.selected();
        if (c == null) {
            Dialogs.error(this, "Hãy chọn một thẻ trong danh sách");
            return;
        }
        if (c.passengerId() != null) {
            Dialogs.error(this, "Thẻ đã gắn với hành khách " + c.passengerName());
            return;
        }
        String q = Dialogs.text(this, "Gắn hành khách cho thẻ " + c.cardId() + ". Nhập tên hoặc số điện thoại", "");
        if (q != null) {
            Async.net(this, () -> app.backend.passengers(q.trim(), 0, DataTable.PAGE_SIZE).items().stream()
                    .filter(p -> p.category() == c.category()).toList(), found -> chooseAndLink(c, found));
        }
    }

    private void chooseAndLink(Card c, List<Passenger> found) {
        if (found.isEmpty()) {
            Dialogs.error(this, "Không có hành khách phù hợp với đối tượng của thẻ (" + c.category().label + ")");
            return;
        }
        JComboBox<Passenger> box = new JComboBox<>(found.toArray(Passenger[]::new));
        Object[] options = {"Gắn", "Hủy"};
        if (JOptionPane.showOptionDialog(this, box, "Hành khách của thẻ " + c.cardId(), JOptionPane.DEFAULT_OPTION,
                JOptionPane.QUESTION_MESSAGE, null, options, options[0]) == 0) {
            Passenger p = (Passenger) box.getSelectedItem();
            Async.net(this, () -> app.admin.linkPassenger(c.cardId(), p.id()), card -> {
                loadCards();
                Dialogs.info(this, "Đã gắn thẻ " + card.cardId() + " với " + p.fullName()
                        + ". Khi có thẻ, dùng 'Ghi lại hồ sơ từ Backend' để ghi hồ sơ lên chip.");
            });
        }
    }

    private void onReissueClicked() {
        Card c = cards.selected();
        if (c == null) {
            Dialogs.error(this, "Hãy chọn thẻ cần cấp lại");
        } else {
            onReissue.accept(c.cardId());
        }
    }
}
