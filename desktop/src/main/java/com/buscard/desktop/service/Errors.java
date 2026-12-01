package com.buscard.desktop.service;

import com.buscard.common.CardStatusException;
import com.buscard.desktop.net.BackendException;
import com.buscard.desktop.net.LocalStorageException;

/** Turns any failure into a message for the operator. */
public final class Errors {

    private Errors() {
    }

    public static String describe(Throwable t) {
        if (t instanceof CardStatusException e) {
            return e.userMessage();
        }
        if (t instanceof ServiceException || t instanceof BackendException || t instanceof LocalStorageException
                || t instanceof IllegalArgumentException) {
            return t.getMessage();
        }
        return "Lỗi hệ thống: " + (t.getMessage() == null ? t.getClass().getSimpleName() : t.getMessage());
    }
}
