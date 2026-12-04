package com.buscard.desktop.net;

/** Không đọc hoặc ghi được dữ liệu cục bộ. Phải báo đến người vận hành: giao dịch có thể gặp rủi ro. */
public class LocalStorageException extends RuntimeException {

    public LocalStorageException(String message, Throwable cause) {
        super(message, cause);
    }
}
