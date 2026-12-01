package com.buscard.desktop.net;

/** The backend is reachable but refuses to handle this request for now (429). */
public class RateLimitedException extends BackendUnavailableException {

    public RateLimitedException(String message) {
        super(message, null);
    }
}
