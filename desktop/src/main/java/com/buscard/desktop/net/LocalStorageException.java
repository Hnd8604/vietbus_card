package com.buscard.desktop.net;

/** Local data could not be read or written. Must reach the operator: transactions may be at risk. */
public class LocalStorageException extends RuntimeException {

    public LocalStorageException(String message, Throwable cause) {
        super(message, cause);
    }
}
