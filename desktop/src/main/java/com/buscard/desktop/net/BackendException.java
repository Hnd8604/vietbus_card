package com.buscard.desktop.net;

/** Any failure of a backend call. Messages are Vietnamese and safe to show to the operator. */
public class BackendException extends RuntimeException {

    public BackendException(String message, Throwable cause) {
        super(message, cause);
    }
}
