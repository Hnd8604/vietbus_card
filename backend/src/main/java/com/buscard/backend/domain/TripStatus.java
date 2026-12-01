package com.buscard.backend.domain;

/** OPEN: on board; UNCLOSED: the passenger boarded again without tapping out. */
public enum TripStatus {
    COMPLETED, OPEN, UNCLOSED
}
