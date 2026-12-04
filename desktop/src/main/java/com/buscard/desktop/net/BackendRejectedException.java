package com.buscard.desktop.net;

/** Backend đã hiểu yêu cầu và từ chối nó (4xx). */
public class BackendRejectedException extends BackendException {

    private final int status;

    public BackendRejectedException(int status, String message) {
        super(message, null);
        this.status = status;
    }

    public int status() {
        return status;
    }
}
