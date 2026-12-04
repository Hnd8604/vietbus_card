package com.buscard.desktop.ui;

import java.awt.BorderLayout;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Function;
import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTable;
import javax.swing.ListSelectionModel;
import javax.swing.SwingConstants;
import javax.swing.table.DefaultTableCellRenderer;
import javax.swing.table.DefaultTableModel;

/** Bảng chỉ đọc các dòng dữ liệu nghiệp vụ, có thể kèm bộ phân trang. */
final class DataTable<T> extends JPanel {

    /** {@code right}: số, căn phải. {@code width}: độ rộng ưu tiên tương đối. */
    record Column<T>(String title, int width, boolean right, Function<T, Object> value) {
    }

    static final int PAGE_SIZE = 50;

    private final List<Column<T>> columns;
    private final List<T> rows = new ArrayList<>();
    private final DefaultTableModel model;
    private final JTable table;
    private final JLabel status = UiTheme.muted(" ");
    private final JButton previous = UiTheme.button("Trang trước", () -> turn(-1));
    private final JButton next = UiTheme.button("Trang sau", () -> turn(1));
    private Runnable loader;
    private int page;

    static <T> Column<T> text(String title, int width, Function<T, Object> value) {
        return new Column<>(title, width, false, value);
    }

    static <T> Column<T> number(String title, int width, Function<T, Object> value) {
        return new Column<>(title, width, true, value);
    }

    DataTable(List<Column<T>> columns) {
        super(new BorderLayout(0, 6));
        this.columns = columns;
        setOpaque(false);
        model = new DefaultTableModel(columns.stream().map(Column::title).toArray(), 0) {
            @Override
            public boolean isCellEditable(int row, int column) {
                return false;
            }
        };
        table = new JTable(model);
        table.setRowHeight(28);
        table.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        table.getTableHeader().setFont(UiTheme.font(java.awt.Font.BOLD, 12));
        table.getTableHeader().setReorderingAllowed(false);
        for (int i = 0; i < columns.size(); i++) {
            DefaultTableCellRenderer renderer = new DefaultTableCellRenderer();
            renderer.setHorizontalAlignment(columns.get(i).right() ? SwingConstants.RIGHT : SwingConstants.LEFT);
            table.getColumnModel().getColumn(i).setCellRenderer(renderer);
            table.getColumnModel().getColumn(i).setPreferredWidth(columns.get(i).width());
        }
        JScrollPane scroll = new JScrollPane(table);
        scroll.setBorder(BorderFactory.createLineBorder(UiTheme.BORDER_SUBTLE));
        add(scroll, BorderLayout.CENTER);
        previous.setVisible(false);
        next.setVisible(false);
        add(UiTheme.row(previous, next, status), BorderLayout.SOUTH);
    }

    /** Bật phân trang; {@code loader} phải tải {@link #page()}. */
    DataTable<T> paged(Runnable pageLoader) {
        this.loader = pageLoader;
        previous.setVisible(true);
        next.setVisible(true);
        return this;
    }

    int page() {
        return page;
    }

    void firstPage() {
        page = 0;
        loader.run();
    }

    private void turn(int delta) {
        page = Math.max(0, page + delta);
        loader.run();
    }

    void show(List<T> items, long total) {
        rows.clear();
        rows.addAll(items);
        model.setRowCount(0);
        for (T item : items) {
            model.addRow(columns.stream().map(c -> c.value().apply(item)).toArray());
        }
        previous.setEnabled(page > 0);
        next.setEnabled((long) (page + 1) * PAGE_SIZE < total);
        status.setText(total == 0 ? "Không có dữ liệu" : loader == null ? total + " dòng"
                : "Trang " + (page + 1) + " - tổng " + total + " dòng");
    }

    void show(List<T> items) {
        show(items, items.size());
    }

    void message(String text) {
        status.setText(text);
    }

    T selected() {
        int i = table.getSelectedRow();
        return i < 0 || i >= rows.size() ? null : rows.get(i);
    }

    void onSelect(Consumer<T> listener) {
        table.getSelectionModel().addListSelectionListener(e -> {
            if (!e.getValueIsAdjusting()) {
                listener.accept(selected());
            }
        });
    }
}
