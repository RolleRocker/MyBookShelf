package com.bookshelf.domain.exception;

/** Another shelf already has the name (ignoring case). */
public class DuplicateShelfException extends BookValidationException {
    public DuplicateShelfException(String message) {
        super(message);
    }
}
