package com.buscard.backend.domain;

/** OPEN: đang trên xe; UNCLOSED: hành khách lên xe lần nữa mà không quẹt xuống. */
public enum TripStatus {
    COMPLETED, OPEN, UNCLOSED
}
