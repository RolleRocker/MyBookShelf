package com.bookshelf.domain.service;

import com.bookshelf.domain.exception.BookValidationException;
import com.bookshelf.domain.model.Book;
import com.bookshelf.domain.port.out.BookEnricher;
import com.bookshelf.domain.port.out.BookRepository;

import java.time.Instant;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Book rules shared by every inbound adapter (REST, CSV import, ...): validation,
 * rating scale, read-status date auto-fill and when to enrich. Adapters parse their
 * input into a {@link Book} and hand it here; nothing reaches the repository without
 * passing {@link #validate(Book)}.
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
    public static final int MAX_SERIES_LENGTH = 200;
    public static final int MAX_SERIES_NUMBER = 9999;

    private static final String RATING_ERROR = "Rating must be between 0.5 and 5 in 0.5 increments";

    private final BookRepository repository;
    private final BookEnricher enricher;

    /**
     * @param enricher fills metadata from an external source; null disables enrichment
     *        (tests, or no network), in which case books are still saved as given
     */
    public BookService(BookRepository repository, BookEnricher enricher) {
        this.repository = Objects.requireNonNull(repository);
        this.enricher = enricher;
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

    /**
     * Validates and saves a new book, then enriches it right away if it has an ISBN or a
     * cover URL to download.
     */
    public Book create(Book book) {
        Book saved = importBook(book);
        if (enricher != null && canEnrich(saved)) {
            enricher.enrichBookAsync(saved.getId(), saved.getIsbn(), saved.getCoverUrl());
        }
        return saved;
    }

    /**
     * Validates and saves a new book without enriching it, for bulk imports: follow up
     * with {@link #enrichInBackground(List)} so the external source is called rate-limited.
     */
    public Book importBook(Book book) {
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

    /** Queues rate-limited enrichment for those of the given books that have an ISBN or a cover URL. */
    public void enrichInBackground(List<Book> books) {
        List<Book> enrichable = books.stream().filter(BookService::canEnrich).toList();
        if (enricher != null && !enrichable.isEmpty()) {
            enricher.reEnrichAll(enrichable);
        }
    }

    /**
     * Queues every book with an ISBN for rate-limited re-enrichment.
     *
     * @return how many books were queued
     * @throws IllegalStateException if there is work but enrichment is disabled
     */
    public int reEnrichAll() {
        List<Book> withIsbn = repository.findAll().stream().filter(BookService::hasIsbn).toList();
        if (withIsbn.isEmpty()) return 0;
        if (enricher == null) throw new IllegalStateException("Open Library service not available");
        return enricher.reEnrichAll(withIsbn);
    }

    /**
     * Stores a book the caller has already merged a partial update into.
     *
     * @param previousIsbn the ISBN before the update
     * @param previousCoverUrl the cover URL before the update: a different, non-blank one
     *        replaces the cover once downloaded
     * @param fieldsInRequest the fields the update set explicitly (including to null):
     *        a read-status change fills or clears the dates not among them, and an ISBN
     *        change clears the enriched fields not among them before re-enriching.
     *        Only these fields, and the ones this method changes itself, are written, so a
     *        concurrent edit or enrichment of the other fields is kept
     * @return the book as stored after the update (without cover bytes)
     */
    public Optional<Book> update(UUID id, Book book, String previousIsbn, String previousCoverUrl,
                                 Set<String> fieldsInRequest) {
        Set<String> written = new java.util.HashSet<>(fieldsInRequest);
        if (fieldsInRequest.contains("readStatus")) {
            applyStatusDates(book, fieldsInRequest.contains("startedAt"), fieldsInRequest.contains("finishedAt"));
            written.add("startedAt");
            written.add("finishedAt");
        }

        boolean reEnrich = enricher != null
            && fieldsInRequest.contains("isbn")
            && hasIsbn(book)
            && !book.getIsbn().equals(previousIsbn);
        if (reEnrich) {
            // Metadata from the old ISBN would describe another edition; let enrichment refill it
            if (!fieldsInRequest.contains("publisher")) book.setPublisher(null);
            if (!fieldsInRequest.contains("publishDate")) book.setPublishDate(null);
            if (!fieldsInRequest.contains("pageCount")) book.setPageCount(null);
            if (!fieldsInRequest.contains("subjects")) book.setSubjects(null);
            if (!fieldsInRequest.contains("coverUrl")) book.setCoverUrl(null);
            book.setCoverData(null);
            written.addAll(List.of("publisher", "publishDate", "pageCount", "subjects", "coverUrl", "coverData"));
        }

        // A new cover URL replaces the cover once it has been downloaded (an ISBN change
        // re-enriches instead, which covers the URL too)
        boolean replaceCover = enricher != null && !reEnrich
            && fieldsInRequest.contains("coverUrl")
            && !isBlank(book.getCoverUrl())
            && !book.getCoverUrl().equals(previousCoverUrl);

        validate(book);
        book.setUpdatedAt(Instant.now());
        Optional<Book> updated = repository.update(id, book, written);

        if (reEnrich) enricher.enrichBookAsync(id, book.getIsbn(), book.getCoverUrl());
        if (replaceCover && updated.isPresent()) enricher.replaceCoverAsync(id, book.getCoverUrl());
        return updated;
    }

    /**
     * Auto-fills or clears startedAt/finishedAt for the book's read status. A date the
     * caller set explicitly is never touched. startedAt is only filled with today when
     * finishedAt is today too, so a book finished in the past never "starts" after it ended.
     */
    private void applyStatusDates(Book book, boolean startedAtExplicit, boolean finishedAtExplicit) {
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
        boolean hasIsbn = hasIsbn(book);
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

        if (book.getSeries() != null) {
            String series = book.getSeries().trim();
            book.setSeries(series.isEmpty() ? null : series);
        }
        checkLength(book.getSeries(), "series", MAX_SERIES_LENGTH);
        Double seriesNumber = book.getSeriesNumber();
        if (seriesNumber != null
                && (seriesNumber.isNaN() || seriesNumber < 0 || seriesNumber > MAX_SERIES_NUMBER)) {
            throw new BookValidationException("seriesNumber must be between 0 and " + MAX_SERIES_NUMBER);
        }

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
        checkDate(book.getPurchasedAt(), "purchasedAt");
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

    private static boolean hasIsbn(Book book) {
        return book.getIsbn() != null && !book.getIsbn().isEmpty();
    }

    /** An ISBN gives metadata and a cover; a cover URL alone still gives a cover. */
    private static boolean canEnrich(Book book) {
        return hasIsbn(book) || (book.getCoverUrl() != null && !book.getCoverUrl().isBlank());
    }

    private static boolean isBlank(String s) {
        return s == null || s.isBlank();
    }
}
