package com.bookshelf.domain.exception;

/** No book belongs to the requested series. */
public class SeriesNotFoundException extends RuntimeException {
    public SeriesNotFoundException(String name) {
        super("Series not found: " + name);
    }
}
