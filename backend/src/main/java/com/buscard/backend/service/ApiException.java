package com.buscard.backend.service;

import org.springframework.http.HttpStatus;

/** Ngoại lệ nghiệp vụ ánh xạ thẳng sang phản hồi lỗi HTTP. */
public class ApiException extends RuntimeException {

    private final HttpStatus status;

    public ApiException(HttpStatus status, String message) {
        super(message);
        this.status = status;
    }

    public HttpStatus getStatus() {
        return status;
    }
}
