package com.buscard.backend.domain;

/** Trạng thái quản trị do backend giữ, độc lập với trạng thái trên chip. */
public enum AdminStatus {
    NORMAL, LOCKED, LOST, REVOKED, REPLACED;

    /** Thẻ REVOKED và REPLACED không bao giờ thay đổi được nữa. */
    public boolean isTerminal() {
        return this == REVOKED || this == REPLACED;
    }
}
