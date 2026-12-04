package com.buscard.backend.domain;

/** Trạng thái hiệu lực của thẻ, suy ra từ trạng thái quản trị, trạng thái chip và ngày hết hạn. */
public enum CardStatus {
    NOT_ACTIVATED, ACTIVE, EXPIRED, LOCKED, LOST, REVOKED, REPLACED
}
