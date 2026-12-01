package com.buscard.desktop.service;

/** A business rule refused the operation. The Vietnamese message is meant for the operator. */
public class ServiceException extends RuntimeException {

    public ServiceException(String message) {
        super(message);
    }

    public ServiceException(String message, Throwable cause) {
        super(message, cause);
    }
}
