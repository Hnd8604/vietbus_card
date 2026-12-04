package com.buscard.desktop.net;

/** Mọi lỗi của một lời gọi backend. Thông báo bằng tiếng Việt và an toàn để hiển thị cho người vận hành. */
public class BackendException extends RuntimeException {

    public BackendException(String message, Throwable cause) {
        super(message, cause);
    }
}
