package com.buscard.backend.security;

import com.buscard.backend.service.ApiException;
import java.util.Locale;
import java.util.regex.Pattern;
import org.springframework.http.HttpStatus;

/** Quy tắc tên đăng nhập và mật khẩu cho mọi tài khoản. */
public final class PasswordPolicy {

    public static final int MIN_LENGTH = 8;
    public static final int MAX_LENGTH = 200;
    private static final Pattern USERNAME = Pattern.compile("[a-z0-9._-]{3,32}");

    private PasswordPolicy() {
    }

    /** Tên đăng nhập không phân biệt hoa thường: lưu và so sánh ở dạng chữ thường. */
    public static String normalizeUsername(String raw) {
        return raw == null ? "" : raw.trim().toLowerCase(Locale.ROOT);
    }

    /** @return tên đăng nhập đã chuẩn hóa */
    public static String checkUsername(String raw) {
        String username = normalizeUsername(raw);
        if (!USERNAME.matcher(username).matches()) {
            throw new ApiException(HttpStatus.BAD_REQUEST,
                    "Tên đăng nhập gồm 3-32 ký tự: chữ thường không dấu, số, dấu chấm, gạch dưới, gạch ngang");
        }
        return username;
    }

    public static void checkPassword(String username, String password) {
        if (password == null || password.length() < MIN_LENGTH || password.length() > MAX_LENGTH) {
            throw new ApiException(HttpStatus.BAD_REQUEST,
                    "Mật khẩu phải dài từ " + MIN_LENGTH + " đến " + MAX_LENGTH + " ký tự");
        }
        if (password.isBlank() || password.trim().equalsIgnoreCase(username)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "Mật khẩu không được trùng tên đăng nhập");
        }
    }
}
