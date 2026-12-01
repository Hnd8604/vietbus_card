package com.buscard.backend.domain;

/** Administrative state kept by the backend, independent of the on-chip state. */
public enum AdminStatus {
    NORMAL, LOCKED, LOST, REVOKED, REPLACED;

    /** REVOKED and REPLACED cards can never change again. */
    public boolean isTerminal() {
        return this == REVOKED || this == REPLACED;
    }
}
