package com.buscard.desktop.net;

/** The backend could not be reached or failed internally (5xx): the request may be retried later. */
public class BackendUnavailableException extends BackendException {

    public BackendUnavailableException(String message, Throwable cause) {
        super(message, cause);
    }
}
