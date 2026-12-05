package com.buscard.backend.domain;

/** Vai trò tài khoản; mỗi tài khoản đã xác thực có đúng một vai trò. */
public enum Role {
    ADMIN, KIOSK, TERMINAL,
    /** Hành khách đăng nhập cổng hành khách: chỉ xem thẻ của mình và tự báo mất. */
    PASSENGER;

    /** Vai trò của nhân viên vận hành (không phải hành khách). */
    public boolean isStaff() {
        return this != PASSENGER;
    }
}
