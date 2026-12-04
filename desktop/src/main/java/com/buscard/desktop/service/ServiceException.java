package com.buscard.desktop.service;

/** Một quy tắc nghiệp vụ đã từ chối thao tác. Thông báo tiếng Việt dành cho người vận hành. */
public class ServiceException extends RuntimeException {

    public ServiceException(String message) {
        super(message);
    }

    public ServiceException(String message, Throwable cause) {
        super(message, cause);
    }
}
