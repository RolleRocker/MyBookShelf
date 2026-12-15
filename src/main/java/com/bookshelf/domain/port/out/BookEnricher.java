package com.bookshelf.domain.port.out;

import com.bookshelf.domain.model.Book;
import java.util.List;
import java.util.UUID;

/**
 * Fills a book's missing metadata and cover in the background (Open Library in production).
 * Both calls return immediately; results are written through {@link BookRepository#applyMetadata}.
 */
public interface BookEnricher {

    /**
     * Enriches one book as soon as possible.
     *
     * @param isbn looked up for metadata and cover; may be null
     * @param coverUrl the book's own cover URL, downloaded when the ISBN gives no cover
     *        (e.g. an imported audiobook without ISBN); may be null
     */
    void enrichBookAsync(UUID bookId, String isbn, String coverUrl);

    /**
     * Downloads the cover at {@code coverUrl} in the background and, only if that works,
     * replaces the book's current cover with it. A failed download keeps the old cover.
     */
    void replaceCoverAsync(UUID bookId, String coverUrl);

    /** Enriches many books one after another, rate-limited; returns how many were queued. */
    int reEnrichAll(List<Book> books);
}
