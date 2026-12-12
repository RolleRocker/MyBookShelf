package com.bookshelf.domain.exception;

/** A book breaks a domain rule; the message is safe to show to the client. */
public class BookValidationException extends RuntimeException {
    public BookValidationException(String message) {
        super(message);
    }
}
