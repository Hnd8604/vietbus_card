package com.buscard.desktop.ui;

import com.buscard.desktop.util.PhotoUtils;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.Image;
import java.awt.image.BufferedImage;
import java.io.File;
import javax.swing.BorderFactory;
import javax.swing.ImageIcon;
import javax.swing.JFileChooser;
import javax.swing.JLabel;
import javax.swing.SwingConstants;
import javax.swing.filechooser.FileNameExtensionFilter;

/** Portrait preview. */
final class PhotoBox extends JLabel {

    private static final int WIDTH = 120;
    private static final int HEIGHT = 160;

    PhotoBox() {
        super("Chưa có ảnh", SwingConstants.CENTER);
        setPreferredSize(new Dimension(WIDTH + 10, HEIGHT + 10));
        setOpaque(true);
        setBackground(new Color(0xF8FAFC));
        setForeground(UiTheme.TEXT_MUTED);
        setBorder(BorderFactory.createLineBorder(UiTheme.BORDER_SUBTLE));
    }

    void show(byte[] jpeg) {
        BufferedImage img = PhotoUtils.bytesToImage(jpeg);
        if (img == null) {
            setIcon(null);
            setText("Chưa có ảnh");
            return;
        }
        double scale = Math.min((double) WIDTH / img.getWidth(), (double) HEIGHT / img.getHeight());
        setText("");
        setIcon(new ImageIcon(img.getScaledInstance(Math.max(1, (int) (img.getWidth() * scale)),
                Math.max(1, (int) (img.getHeight() * scale)), Image.SCALE_SMOOTH)));
    }

    /** Lets the operator pick an image file; null when cancelled. */
    File chooseFile() {
        JFileChooser chooser = new JFileChooser();
        chooser.setFileFilter(new FileNameExtensionFilter("Hình ảnh (JPG, PNG)", "jpg", "jpeg", "png"));
        return chooser.showOpenDialog(this) == JFileChooser.APPROVE_OPTION ? chooser.getSelectedFile() : null;
    }
}
