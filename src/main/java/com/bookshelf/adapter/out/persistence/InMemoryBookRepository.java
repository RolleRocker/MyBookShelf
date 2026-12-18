package com.bookshelf.adapter.out.persistence;

import com.bookshelf.domain.model.Book;
import com.bookshelf.domain.model.BookMetadata;
import com.bookshelf.domain.model.ReadStatus;
import com.bookshelf.domain.port.out.BookRepository;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

public class InMemoryBookRepository implements BookRepository {

    private final ConcurrentHashMap<UUID, Book> store = new ConcurrentHashMap<>();

    @Override
    public List<Book> findAll() {
        return new ArrayList<>(store.values());
    }

    @Override
    public List<Book> findByGenre(String genre) {
        return store.values().stream()
                .filter(b -> b.getGenre() != null && b.getGenre().equalsIgnoreCase(genre))
                .toList();
    }

    @Override
    public List<Book> findByReadStatus(ReadStatus readStatus) {
        return store.values().stream()
                .filter(b -> b.getReadStatus() == readStatus)
                .toList();
    }

    @Override
    public List<Book> findBySearch(String query) {
        String q = query.toLowerCase();
        return store.values().stream()
            .filter(b -> (b.getTitle() != null && b.getTitle().toLowerCase().contains(q))
                      || (b.getAuthor() != null && b.getAuthor().toLowerCase().contains(q)))
            .sorted(Comparator.comparing(b -> b.getCreatedAt() != null ? b.getCreatedAt() : Instant.EPOCH))
            .toList();
    }

    @Override
    public List<Book> findBySubject(String subject) {
        String q = subject.toLowerCase();
        return store.values().stream()
            .filter(b -> b.getSubjects() != null && b.getSubjects().stream()
                .anyMatch(s -> s.toLowerCase().contains(q)))
            .sorted(Comparator.comparing(b -> b.getCreatedAt() != null ? b.getCreatedAt() : Instant.EPOCH))
            .toList();
    }

    @Override
    public Optional<Book> findById(UUID id) {
        return Optional.ofNullable(store.get(id));
    }

    @Override
    public Optional<byte[]> findCover(UUID id) {
        Book book = store.get(id);
        if (book == null || !book.hasCover()) return Optional.empty();
        return Optional.of(book.getCoverData());
    }

    @Override
    public Optional<Book> findByIsbn(String isbn) {
        if (isbn == null) return Optional.empty();
        return store.values().stream()
                .filter(b -> isbn.equals(b.getIsbn()))
                .min(Comparator.comparing(Book::getCreatedAt, Comparator.nullsLast(Comparator.naturalOrder())));
    }

    @Override
    public Book save(Book book) {
        store.put(book.getId(), book);
        return book;
    }

    @Override
    public Optional<Book> update(UUID id, Book book, Set<String> fields) {
        Book stored = store.get(id);
        if (stored == null) return Optional.empty();
        // Callers usually pass the stored object itself (findById returns it), in which case
        // the fields are already in place; otherwise copy only the named ones, like the Jdbc version.
        if (book != stored) {
            for (String f : fields) copyField(f, book, stored);
        }
        stored.setUpdatedAt(book.getUpdatedAt() != null ? book.getUpdatedAt() : Instant.now());
        return Optional.of(stored);
    }

    private static void copyField(String field, Book from, Book to) {
        switch (field) {
            case "title" -> to.setTitle(from.getTitle());
            case "author" -> to.setAuthor(from.getAuthor());
            case "genre" -> to.setGenre(from.getGenre());
            case "rating" -> to.setRating(from.getRating());
            case "isbn" -> to.setIsbn(from.getIsbn());
            case "publisher" -> to.setPublisher(from.getPublisher());
            case "publishDate" -> to.setPublishDate(from.getPublishDate());
            case "pageCount" -> to.setPageCount(from.getPageCount());
            case "subjects" -> to.setSubjects(from.getSubjects());
            case "readStatus" -> to.setReadStatus(from.getReadStatus());
            case "coverData" -> to.setCoverData(from.getCoverData());
            case "coverUrl" -> to.setCoverUrl(from.getCoverUrl());
            case "readingProgress" -> to.setReadingProgress(from.getReadingProgress());
            case "review" -> to.setReview(from.getReview());
            case "startedAt" -> to.setStartedAt(from.getStartedAt());
            case "finishedAt" -> to.setFinishedAt(from.getFinishedAt());
            case "purchasedAt" -> to.setPurchasedAt(from.getPurchasedAt());
            case "format" -> to.setFormat(from.getFormat());
            case "series" -> to.setSeries(from.getSeries());
            case "seriesNumber" -> to.setSeriesNumber(from.getSeriesNumber());
            default -> { }
        }
    }

    @Override
    public boolean delete(UUID id) {
        return store.remove(id) != null;
    }

    @Override
    public void replaceCover(UUID bookId, byte[] coverData) {
        Book book = store.get(bookId);
        if (book != null) book.setCoverData(coverData);
    }

    @Override
    public void applyMetadata(UUID bookId, BookMetadata metadata, byte[] coverData) {
        Book book = store.get(bookId);
        if (book == null) return;

        if (metadata != null) {
            if (book.getTitle() == null && metadata.getTitle() != null) {
                book.setTitle(metadata.getTitle());
            }
            if (book.getAuthor() == null && metadata.getAuthor() != null) {
                book.setAuthor(metadata.getAuthor());
            }
            if (book.getPublisher() == null && metadata.getPublisher() != null) {
                book.setPublisher(metadata.getPublisher());
            }
            if (book.getPublishDate() == null && metadata.getPublishDate() != null) {
                book.setPublishDate(metadata.getPublishDate());
            }
            if (book.getPageCount() == null && metadata.getPageCount() != null) {
                book.setPageCount(metadata.getPageCount());
            }
            if (book.getSubjects() == null && metadata.getSubjects() != null) {
                book.setSubjects(metadata.getSubjects());
            }
            if (book.getCoverUrl() == null && metadata.getCoverUrl() != null) {
                book.setCoverUrl(metadata.getCoverUrl());
            }
            if (book.getGenre() == null && metadata.getGenre() != null) {
                book.setGenre(metadata.getGenre());
            }
        }
        if (book.getCoverData() == null && coverData != null) {
            book.setCoverData(coverData);
        }
        book.setUpdatedAt(Instant.now());
    }

    /** Test helper: empties the store between tests. */
    public void clear() {
        store.clear();
    }
}
