package com.buscard.desktop.net;

/** Không có token, hoặc token không còn được chấp nhận (401). Người vận hành phải đăng nhập lại. */
public class AuthRequiredException extends BackendRejectedException {

    public AuthRequiredException(String message) {
        super(401, message);
    }
}
