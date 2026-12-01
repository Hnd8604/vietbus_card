package com.buscard.backend.domain;

/**
 * Why a card is blacklisted, in increasing precedence: a card has one entry, and a weaker reason never
 * overwrites a stronger one (so cancelling a loss report cannot lift a fraud or manual ban).
 */
public enum BlacklistSource {
    LOST, MANUAL, FRAUD, REPLACED, REVOKED
}
