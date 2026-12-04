package com.buscard.desktop.net;

/** Backend kết nối được nhưng tạm thời từ chối xử lý yêu cầu này (429). */
public class RateLimitedException extends BackendUnavailableException {

    public RateLimitedException(String message) {
        super(message, null);
    }
}
