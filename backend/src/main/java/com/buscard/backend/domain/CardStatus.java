package com.buscard.backend.domain;

/** Effective card status, derived from the admin status, the chip state and the expiry date. */
public enum CardStatus {
    NOT_ACTIVATED, ACTIVE, EXPIRED, LOCKED, LOST, REVOKED, REPLACED
}
