package com.bookshelf.domain.port.out;

import com.bookshelf.domain.model.Book;
import com.bookshelf.domain.model.BookMetadata;
import com.bookshelf.domain.model.ReadStatus;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface BookRepository {
    List<Book> findAll();
    List<Book> findByGenre(String genre);
    List<Book> findByReadStatus(ReadStatus readStatus);
    List<Book> findBySearch(String query);
    List<Book> findBySubject(String subject);
    Optional<Book> findById(UUID id);
    Optional<Book> findByIsbn(String isbn);
    Book save(Book book);
    Optional<Book> update(UUID id, Book updates);
    boolean delete(UUID id);
    /** Fills fields that are still null from enrichment; never overwrites user data. */
    void applyMetadata(UUID bookId, BookMetadata metadata, byte[] coverData);
    /** Overwrites the book's cover image (unlike applyMetadata, which only fills a missing one). */
    void replaceCover(UUID bookId, byte[] coverData);
}
