package com.buscard.desktop.ui;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.Rectangle;
import java.awt.RenderingHints;
import java.awt.event.MouseEvent;
import java.awt.geom.Path2D;
import java.util.ArrayList;
import java.util.List;
import java.util.function.LongFunction;
import javax.swing.JComponent;
import javax.swing.ToolTipManager;

/** Cột chồng theo từng nhóm (ngày), kèm chú thích, lưới mờ và tooltip cho mỗi cột. */
final class StackedBarChart extends JComponent {

    record Bar(String label, long[] values) {
        long total() {
            long t = 0;
            for (long v : values) {
                t += v;
            }
            return t;
        }
    }

    private static final Color GRID = new Color(0xE7E7E7);
    private static final int TOP = 34;
    private static final int BOTTOM = 26;

    private final String[] series;
    private final Color[] colors;
    private final LongFunction<String> format;
    private List<Bar> bars = List.of();
    private final List<Rectangle> hits = new ArrayList<>();

    StackedBarChart(String[] series, Color[] colors, LongFunction<String> format) {
        this.series = series;
        this.colors = colors;
        this.format = format;
        setPreferredSize(new Dimension(420, 240));
        ToolTipManager.sharedInstance().registerComponent(this);
    }

    void show(List<Bar> data) {
        bars = data;
        repaint();
    }

    @Override
    public String getToolTipText(MouseEvent e) {
        for (int i = 0; i < hits.size() && i < bars.size(); i++) {
            if (hits.get(i).contains(e.getPoint())) {
                Bar b = bars.get(i);
                StringBuilder s = new StringBuilder("<html><b>").append(b.label()).append(": ")
                        .append(format.apply(b.total())).append("</b>");
                for (int k = 0; k < series.length; k++) {
                    s.append("<br>").append(series[k]).append(": ").append(format.apply(b.values()[k]));
                }
                return s.append("</html>").toString();
            }
        }
        return null;
    }

    @Override
    protected void paintComponent(Graphics graphics) {
        Graphics2D g = (Graphics2D) graphics.create();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        g.setFont(UiTheme.font(Font.PLAIN, 11));
        FontMetrics fm = g.getFontMetrics();
        legend(g, fm);
        hits.clear();
        if (bars.isEmpty()) {
            g.setColor(UiTheme.TEXT_MUTED);
            String none = "Không có dữ liệu trong khoảng này";
            g.drawString(none, (getWidth() - fm.stringWidth(none)) / 2, getHeight() / 2);
            g.dispose();
            return;
        }
        long step = niceStep(bars.stream().mapToLong(Bar::total).max().orElse(0));
        long top = step * 4;
        int left = fm.stringWidth(format.apply(top)) + 10;
        int plotH = getHeight() - TOP - BOTTOM;
        int plotW = getWidth() - left - 6;
        int base = TOP + plotH;
        for (int i = 0; i <= 4; i++) {
            int y = base - plotH * i / 4;
            g.setColor(i == 0 ? new Color(0xC2C2C2) : GRID);
            g.drawLine(left, y, left + plotW, y);
            g.setColor(UiTheme.TEXT_MUTED);
            String tick = format.apply(step * i);
            g.drawString(tick, left - 6 - fm.stringWidth(tick), y + 4);
        }
        double slot = (double) plotW / bars.size();
        int width = (int) Math.max(3, Math.min(36, slot * 0.55));
        int every = (int) Math.ceil((fm.stringWidth("00-00") + 8) / slot);
        for (int i = 0; i < bars.size(); i++) {
            Bar b = bars.get(i);
            int x = (int) (left + slot * i + (slot - width) / 2);
            int y = base;
            int lastSeries = -1;
            for (int k = 0; k < series.length; k++) {
                lastSeries = b.values()[k] > 0 ? k : lastSeries;
            }
            for (int k = 0; k < series.length; k++) {
                int h = (int) Math.round((double) plotH * b.values()[k] / top);
                if (h <= 0) {
                    continue;
                }
                g.setColor(colors[k]);
                int gap = y == base || h < 4 ? 0 : 2; // khoảng hở bề mặt giữa các đoạn chồng
                segment(g, x, y - h, width, h - gap, k == lastSeries);
                y -= h;
            }
            hits.add(new Rectangle((int) (left + slot * i), TOP, (int) Math.ceil(slot), plotH + BOTTOM));
            if (i % every == 0) {
                g.setColor(UiTheme.TEXT_MUTED);
                g.drawString(b.label(), (int) (left + slot * i + (slot - fm.stringWidth(b.label())) / 2), base + 17);
            }
        }
        g.dispose();
    }

    /** Chỉ đầu dữ liệu (đỉnh cột chồng) được bo tròn. */
    private static void segment(Graphics2D g, int x, int y, int w, int h, boolean rounded) {
        int r = rounded ? Math.min(4, Math.min(w / 2, h)) : 0;
        Path2D p = new Path2D.Double();
        p.moveTo(x, y + h);
        p.lineTo(x, y + r);
        p.quadTo(x, y, x + r, y);
        p.lineTo(x + w - r, y);
        p.quadTo(x + w, y, x + w, y + r);
        p.lineTo(x + w, y + h);
        p.closePath();
        g.fill(p);
    }

    private void legend(Graphics2D g, FontMetrics fm) {
        int x = 2;
        g.setStroke(new BasicStroke(1f));
        for (int k = 0; k < series.length; k++) {
            g.setColor(colors[k]);
            g.fillRoundRect(x, 6, 11, 11, 4, 4);
            g.setColor(UiTheme.TEXT_PRIMARY);
            g.drawString(series[k], x + 16, 16);
            x += 16 + fm.stringWidth(series[k]) + 18;
        }
    }

    /** Giá trị 1/2/2.5/5 x 10^n nhỏ nhất sao cho bốn bước đạt tới {@code max}. */
    static long niceStep(long max) {
        long pow = 1;
        while (true) {
            for (double m : new double[] {1, 2, 2.5, 5}) {
                double step = m * pow;
                if (step == Math.rint(step) && step * 4 >= max) {
                    return (long) step;
                }
            }
            pow *= 10;
        }
    }
}
