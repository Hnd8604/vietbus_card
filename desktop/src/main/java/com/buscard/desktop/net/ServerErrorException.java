package com.buscard.desktop.net;

/**
 * The backend (or something in front of it) answered, but failed on this request (5xx, 408, an unexpected redirect).
 * Other requests may still succeed.
 */
public class ServerErrorException extends BackendUnavailableException {

    public ServerErrorException(String message) {
        super(message, null);
    }
}
