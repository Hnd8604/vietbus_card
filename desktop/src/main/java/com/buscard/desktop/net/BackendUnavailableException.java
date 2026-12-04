package com.buscard.desktop.net;

/** Không kết nối được backend hoặc backend lỗi nội bộ (5xx): yêu cầu có thể được thử lại sau. */
public class BackendUnavailableException extends BackendException {

    public BackendUnavailableException(String message, Throwable cause) {
        super(message, cause);
    }
}
