package com.bookshelf.domain.port.out;

import com.bookshelf.domain.model.Book;
import com.bookshelf.domain.model.BookMetadata;
import com.bookshelf.domain.model.ReadStatus;

import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * List queries ({@code findAll}, {@code findBy...} except {@code findById}) leave the cover
 * bytes out and set {@link Book#hasCover()} instead; read the bytes with {@link #findCover}.
 */
public interface BookRepository {
    List<Book> findAll();
    List<Book> findByGenre(String genre);
    List<Book> findByReadStatus(ReadStatus readStatus);
    List<Book> findBySearch(String query);
    List<Book> findBySubject(String subject);
    /** The whole book, cover bytes included. */
    Optional<Book> findById(UUID id);
    /** The stored cover image, or empty if the book has none or does not exist. */
    Optional<byte[]> findCover(UUID id);
    Optional<Book> findByIsbn(String isbn);
    Book save(Book book);
    /**
     * Writes only the named fields of {@code book} (its property names, e.g. {@code rating},
     * {@code readStatus}; {@code coverData} writes the cover), plus {@code updatedAt}. Columns
     * not named keep whatever is stored, so a concurrent edit or enrichment is not overwritten
     * by stale values. Unknown names are ignored.
     *
     * @return the book as stored after the update (without cover bytes), or empty if it doesn't exist
     */
    Optional<Book> update(UUID id, Book book, Set<String> fields);
    boolean delete(UUID id);
    /** Fills fields that are still null from enrichment; never overwrites user data. */
    void applyMetadata(UUID bookId, BookMetadata metadata, byte[] coverData);
    /** Overwrites the book's cover image (unlike applyMetadata, which only fills a missing one). */
    void replaceCover(UUID bookId, byte[] coverData);
}
