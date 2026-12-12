package com.bookshelf.domain.port.out;

import com.bookshelf.domain.model.Book;
import java.util.List;
import java.util.UUID;

/**
 * Fills a book's missing metadata and cover in the background (Open Library in production).
 * Both calls return immediately; results are written through {@link BookRepository#applyMetadata}.
 */
public interface BookEnricher {

    /** Enriches one book as soon as possible. */
    void enrichBookAsync(UUID bookId, String isbn);

    /** Enriches many books one after another, rate-limited; returns how many were queued. */
    int reEnrichAll(List<Book> books);
}
