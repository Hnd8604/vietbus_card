package com.buscard.desktop.net;

/** The backend understood the request and refused it (4xx). */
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
