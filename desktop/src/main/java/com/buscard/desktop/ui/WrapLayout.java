package com.buscard.desktop.ui;

import java.awt.Component;
import java.awt.Container;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Insets;

/** FlowLayout có chiều cao ưu tiên tính đến việc xuống dòng theo độ rộng hiện tại của container. */
final class WrapLayout extends FlowLayout {

    WrapLayout(int align, int hgap, int vgap) {
        super(align, hgap, vgap);
    }

    @Override
    public Dimension preferredLayoutSize(Container target) {
        synchronized (target.getTreeLock()) {
            int available = target.getWidth();
            if (available <= 0) {
                Container parent = target.getParent();
                available = parent == null || parent.getWidth() <= 0 ? Integer.MAX_VALUE : parent.getWidth();
            }
            Insets in = target.getInsets();
            int max = available - in.left - in.right - getHgap() * 2;
            int width = 0;
            int rowWidth = 0;
            int rowHeight = 0;
            int height = in.top + in.bottom + getVgap() * 2;
            for (Component c : target.getComponents()) {
                if (!c.isVisible()) {
                    continue;
                }
                Dimension d = c.getPreferredSize();
                if (rowWidth > 0 && rowWidth + getHgap() + d.width > max) {
                    height += rowHeight + getVgap();
                    rowWidth = 0;
                    rowHeight = 0;
                }
                rowWidth += (rowWidth > 0 ? getHgap() : 0) + d.width;
                rowHeight = Math.max(rowHeight, d.height);
                width = Math.max(width, rowWidth);
            }
            return new Dimension(width + in.left + in.right + getHgap() * 2, height + rowHeight);
        }
    }

    @Override
    public Dimension minimumLayoutSize(Container target) {
        Dimension d = preferredLayoutSize(target);
        return new Dimension(Math.min(d.width, 200), d.height);
    }
}
