package com.buscard.common;

import com.buscard.common.CardConstants.Category;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.Arrays;

/**
 * Hồ sơ hành khách lưu mã hóa AES trên thẻ, dạng TLV: tag(1) len(1) value.
 * Tag: 01 họ tên (UTF-8), 02 ngày sinh (ngày 4 byte), 03 số điện thoại (ASCII), 04 đối tượng (1 byte).
 * Thẻ coi khối dữ liệu là mờ; tối đa 192 byte.
 */
public record PassengerProfile(String fullName, LocalDate dateOfBirth, String phone, Category category) {

    private static final int T_NAME = 0x01;
    private static final int T_DOB = 0x02;
    private static final int T_PHONE = 0x03;
    private static final int T_CATEGORY = 0x04;

    public byte[] encode() {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        tlv(out, T_NAME, fullName.getBytes(StandardCharsets.UTF_8));
        tlv(out, T_DOB, CardCodec.date(dateOfBirth));
        tlv(out, T_PHONE, phone.getBytes(StandardCharsets.US_ASCII));
        tlv(out, T_CATEGORY, new byte[] {(byte) category.code});
        byte[] b = out.toByteArray();
        if (b.length > CardConstants.PROFILE_MAX) {
            throw new IllegalArgumentException("Profile too long for card: " + b.length + " bytes");
        }
        return b;
    }

    public static PassengerProfile decode(byte[] b) {
        String name = "";
        LocalDate dob = null;
        String phone = "";
        Category category = Category.NORMAL;
        int o = 0;
        while (o < b.length) {
            if (o + 2 > b.length) {
                throw new IllegalArgumentException("Truncated profile TLV header at offset " + o);
            }
            int tag = b[o] & 0xFF;
            int len = b[o + 1] & 0xFF;
            if (o + 2 + len > b.length) {
                throw new IllegalArgumentException("Truncated profile TLV value at offset " + o);
            }
            byte[] v = Arrays.copyOfRange(b, o + 2, o + 2 + len);
            switch (tag) {
                case T_NAME -> name = new String(v, StandardCharsets.UTF_8);
                case T_DOB -> dob = CardCodec.readDate(v, 0);
                case T_PHONE -> phone = new String(v, StandardCharsets.US_ASCII);
                case T_CATEGORY -> category = Category.of(v[0]);
                default -> { /* tương thích về sau: bỏ qua tag không biết */ }
            }
            o += 2 + len;
        }
        return new PassengerProfile(name, dob, phone, category);
    }

    private static void tlv(ByteArrayOutputStream out, int tag, byte[] value) {
        if (value.length > 255) {
            throw new IllegalArgumentException("TLV value too long");
        }
        out.write(tag);
        out.write(value.length);
        out.writeBytes(value);
    }
}
