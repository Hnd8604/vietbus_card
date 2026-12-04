package com.buscard.desktop.util;

import com.buscard.common.CardConstants;
import java.awt.Graphics2D;
import java.awt.Image;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.util.Iterator;
import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import javax.imageio.stream.MemoryCacheImageOutputStream;

/** Hàm hỗ trợ nén ảnh chân dung hành khách cho vừa giới hạn EEPROM 8286 byte của thẻ. */
public final class PhotoUtils {

    /** Thẻ chứa được 8286 byte, backend 8 KB: giới hạn nhỏ hơn áp dụng cho cả hai. */
    public static final int MAX_BYTES = Math.min(8 * 1024, CardConstants.PHOTO_MAX - 2);

    private PhotoUtils() {
    }

    public static byte[] preparePhotoForCard(File file) throws IOException {
        BufferedImage src = ImageIO.read(file);
        if (src == null) {
            throw new IOException("Không đọc được tệp ảnh: " + file.getName());
        }

        // Co về kích thước ảnh chân dung chuẩn của thẻ (tối đa rộng 180 x cao 240)
        int targetW = 180;
        int targetH = 240;
        double srcRatio = (double) src.getWidth() / src.getHeight();
        double targetRatio = (double) targetW / targetH;
        if (srcRatio > targetRatio) {
            targetH = (int) (targetW / srcRatio);
        } else {
            targetW = (int) (targetH * srcRatio);
        }

        BufferedImage resized = new BufferedImage(targetW, targetH, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = resized.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
        g.drawImage(src, 0, 0, targetW, targetH, null);
        g.dispose();

        // Nén với chất lượng JPEG, giảm dần chất lượng nếu vượt kích thước tối đa
        int maxAllowed = MAX_BYTES;
        for (float quality = 0.85f; quality >= 0.04f; quality -= 0.10f) {
            byte[] jpeg = writeJpeg(resized, quality);
            if (jpeg.length <= maxAllowed) {
                return jpeg;
            }
        }
        throw new IOException("Ảnh quá chi tiết, không nén được xuống " + maxAllowed + " byte");
    }

    public static BufferedImage bytesToImage(byte[] jpegBytes) {
        if (jpegBytes == null || jpegBytes.length == 0) {
            return null;
        }
        try {
            return ImageIO.read(new ByteArrayInputStream(jpegBytes));
        } catch (IOException e) {
            return null;
        }
    }

    private static byte[] writeJpeg(BufferedImage img, float quality) throws IOException {
        Iterator<ImageWriter> writers = ImageIO.getImageWritersByFormatName("jpg");
        if (!writers.hasNext()) {
            throw new IllegalStateException("No JPEG writer found");
        }
        ImageWriter writer = writers.next();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (MemoryCacheImageOutputStream mcos = new MemoryCacheImageOutputStream(out)) {
            writer.setOutput(mcos);
            ImageWriteParam param = writer.getDefaultWriteParam();
            param.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
            param.setCompressionQuality(quality);
            writer.write(null, new IIOImage(img, null, null), param);
        } finally {
            writer.dispose();
        }
        return out.toByteArray();
    }
}
