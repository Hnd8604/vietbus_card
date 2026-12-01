package com.buscard.desktop.net;

/** No token, or the token is no longer accepted (401). The operator has to log in again. */
public class AuthRequiredException extends BackendRejectedException {

    public AuthRequiredException(String message) {
        super(401, message);
    }
}
