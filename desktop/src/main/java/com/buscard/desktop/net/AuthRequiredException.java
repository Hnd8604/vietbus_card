package com.buscard.desktop.net;

/** Không có token, hoặc token không còn được chấp nhận (401). Người vận hành phải đăng nhập lại. */
public class AuthRequiredException extends BackendRejectedException {

    private final String backendMessage;

    public AuthRequiredException(String message) {
        this(message, null);
    }

    /** {@code backendMessage}: lời giải thích của Backend (ví dụ tài khoản bị vô hiệu hóa), có thể null. */
    public AuthRequiredException(String message, String backendMessage) {
        super(401, message);
        this.backendMessage = backendMessage;
    }

    public String backendMessage() {
        return backendMessage;
    }
}
