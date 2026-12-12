package com.bookshelf.domain.service;

import com.bookshelf.domain.exception.BookValidationException;
import com.bookshelf.domain.model.Book;
import com.bookshelf.domain.model.ReadStatus;
import com.bookshelf.domain.port.out.BookRepository;

import java.time.Instant;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Book rules shared by every inbound adapter (REST, CSV import, ...): validation,
 * rating scale and read-status date auto-fill. Adapters parse their input into a
 * {@link Book} and hand it here; nothing reaches the repository without passing
 * {@link #validate(Book)}.
 */
public class BookService {

    public static final int MAX_TITLE_LENGTH = 500;
    public static final int MAX_AUTHOR_LENGTH = 500;
    public static final int MAX_GENRE_LENGTH = 100;
    public static final int MAX_PUBLISHER_LENGTH = 500;
    public static final int MAX_PUBLISH_DATE_LENGTH = 50;
    public static final int MAX_REVIEW_LENGTH = 5000;
    public static final int MAX_COVER_URL_LENGTH = 2048;
    public static final int MAX_SUBJECTS_COUNT = 50;
    public static final int MAX_SUBJECT_LENGTH = 200;

    private static final String RATING_ERROR = "Rating must be between 0.5 and 5 in 0.5 increments";

    private final BookRepository repository;

    public BookService(BookRepository repository) {
        this.repository = repository;
    }

    /**
     * Converts a star rating (0.5-5.0 in 0.5 steps) to the internal scale (1-10).
     */
    public static int ratingFromStars(double stars) {
        int internal = (int) Math.round(stars * 2);
        if (internal < 1 || internal > 10 || Math.abs(stars * 2 - internal) > 0.01) {
            throw new BookValidationException(RATING_ERROR);
        }
        return internal;
    }

    /** Validates, fills status dates and timestamps, and saves a new book. */
    public Book create(Book book) {
        if (book.getReadStatus() != null) {
            applyStatusDates(book, book.getStartedAt() != null, book.getFinishedAt() != null);
        }
        if (book.getRating() == null) book.setRating(0);
        validate(book);

        if (book.getId() == null) book.setId(UUID.randomUUID());
        Instant now = Instant.now();
        if (book.getCreatedAt() == null) book.setCreatedAt(now);
        book.setUpdatedAt(now);
        return repository.save(book);
    }

    /** Validates an already-merged book and stores it. */
    public Optional<Book> update(UUID id, Book book) {
        validate(book);
        book.setUpdatedAt(Instant.now());
        return repository.update(id, book);
    }

    /**
     * Auto-fills or clears startedAt/finishedAt for the book's read status. A date the
     * caller set explicitly is never touched. startedAt is only filled with today when
     * finishedAt is today too, so a book finished in the past never "starts" after it ended.
     */
    public void applyStatusDates(Book book, boolean startedAtExplicit, boolean finishedAtExplicit) {
        String today = LocalDate.now().toString();
        switch (book.getReadStatus()) {
            case READING -> {
                if (!startedAtExplicit && book.getStartedAt() == null) book.setStartedAt(today);
                if (!finishedAtExplicit) book.setFinishedAt(null);
            }
            case FINISHED -> {
                if (!finishedAtExplicit && book.getFinishedAt() == null) book.setFinishedAt(today);
                if (!startedAtExplicit && book.getStartedAt() == null && today.equals(book.getFinishedAt())) {
                    book.setStartedAt(today);
                }
            }
            case DNF -> {
                if (!finishedAtExplicit && book.getFinishedAt() == null) book.setFinishedAt(today);
            }
            case WANT_TO_READ -> {
                if (!startedAtExplicit) book.setStartedAt(null);
                if (!finishedAtExplicit) book.setFinishedAt(null);
            }
        }
    }

    /** Throws {@link BookValidationException} on the first rule the book breaks. */
    public void validate(Book book) {
        boolean hasIsbn = book.getIsbn() != null && !book.getIsbn().isEmpty();
        if (!hasIsbn && isBlank(book.getTitle())) throw new BookValidationException("title is required");
        if (!hasIsbn && isBlank(book.getAuthor())) throw new BookValidationException("author is required");
        if (book.getReadStatus() == null) throw new BookValidationException("readStatus is required");
        if (!isValidIsbn(book.getIsbn())) throw new BookValidationException("Invalid ISBN format");

        Integer rating = book.getRating();
        if (rating != null && rating != 0 && (rating < 1 || rating > 10)) {
            throw new BookValidationException(RATING_ERROR);
        }

        Integer progress = book.getReadingProgress();
        if (progress != null && (progress < 0 || progress > 100)) {
            throw new BookValidationException("readingProgress must be between 0 and 100");
        }

        checkLength(book.getTitle(), "title", MAX_TITLE_LENGTH);
        checkLength(book.getAuthor(), "author", MAX_AUTHOR_LENGTH);
        checkLength(book.getGenre(), "genre", MAX_GENRE_LENGTH);
        checkLength(book.getPublisher(), "publisher", MAX_PUBLISHER_LENGTH);
        checkLength(book.getPublishDate(), "publishDate", MAX_PUBLISH_DATE_LENGTH);
        checkLength(book.getReview(), "review", MAX_REVIEW_LENGTH);
        checkLength(book.getCoverUrl(), "coverUrl", MAX_COVER_URL_LENGTH);

        List<String> subjects = book.getSubjects();
        if (subjects != null) {
            if (subjects.size() > MAX_SUBJECTS_COUNT) {
                throw new BookValidationException("maximum 50 subjects allowed");
            }
            for (String s : subjects) {
                if (s != null && s.length() > MAX_SUBJECT_LENGTH) {
                    throw new BookValidationException("each subject must be 200 characters or fewer");
                }
            }
        }

        checkDate(book.getStartedAt(), "startedAt");
        checkDate(book.getFinishedAt(), "finishedAt");
        if (book.getStartedAt() != null && book.getFinishedAt() != null
                && book.getFinishedAt().compareTo(book.getStartedAt()) < 0) {
            throw new BookValidationException("finishedAt cannot be before startedAt");
        }
    }

    public static boolean isValidIsbn(String isbn) {
        if (isbn == null) return true;
        if (isbn.length() == 13) return isbn.matches("\\d{13}") &&
            (isbn.startsWith("978") || isbn.startsWith("979"));
        if (isbn.length() == 10) return isbn.matches("\\d{9}[\\dX]");
        return false;
    }

    private static void checkLength(String value, String field, int max) {
        if (value != null && value.length() > max) {
            throw new BookValidationException(field + " exceeds maximum length of " + max);
        }
    }

    private static void checkDate(String date, String field) {
        if (date == null) return;
        LocalDate parsed;
        try {
            if (!date.matches("\\d{4}-\\d{2}-\\d{2}")) throw new DateTimeParseException("", date, 0);
            parsed = LocalDate.parse(date);
        } catch (DateTimeParseException e) {
            throw new BookValidationException("Invalid " + field + " date format (must be YYYY-MM-DD)");
        }
        if (parsed.isAfter(LocalDate.now())) {
            throw new BookValidationException(field + " cannot be in the future");
        }
    }

    private static boolean isBlank(String s) {
        return s == null || s.isBlank();
    }
}
