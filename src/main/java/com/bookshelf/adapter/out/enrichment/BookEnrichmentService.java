package com.bookshelf.adapter.out.enrichment;

import com.bookshelf.domain.model.Book;
import com.bookshelf.domain.model.BookMetadata;
import com.bookshelf.domain.port.out.BookEnricher;
import com.bookshelf.domain.port.out.BookMetadataFetcher;
import com.bookshelf.domain.port.out.BookRepository;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

public class BookEnrichmentService implements BookEnricher {

    private static final org.slf4j.Logger logger = org.slf4j.LoggerFactory.getLogger(BookEnrichmentService.class);

    /** Between books looked up by ISBN: Open Library asks clients to keep a slow pace. */
    private static final long RE_ENRICH_DELAY_MS = 3000;
    /** Between books that only download a cover from their own URL (an image CDN). */
    private static final long COVER_ONLY_DELAY_MS = 300;

    private final BookRepository repository;
    private final BookMetadataFetcher fetcher;
    private final ExecutorService executor;

    public BookEnrichmentService(BookRepository repository, BookMetadataFetcher fetcher) {
        this.repository = repository;
        this.fetcher = fetcher;
        this.executor = Executors.newSingleThreadExecutor();
    }

    @Override
    public void enrichBookAsync(UUID bookId, String isbn, String coverUrl) {
        executor.submit(() -> {
            try {
                enrich(bookId, isbn, coverUrl);
            } catch (Exception e) {
                logger.error("Enrichment failed for book {} (ISBN {})", bookId, isbn, e);
            }
        });
    }

    @Override
    public void replaceCoverAsync(UUID bookId, String coverUrl) {
        executor.submit(() -> {
            try {
                byte[] coverData = fetcher.fetchCoverByUrl(coverUrl);
                if (coverData != null) {
                    repository.replaceCover(bookId, coverData);
                } else {
                    logger.warn("New cover for book {} could not be downloaded; keeping the old one", bookId);
                }
            } catch (Exception e) {
                logger.error("Cover replacement failed for book {}", bookId, e);
            }
        });
    }

    /**
     * Looks up metadata and cover by ISBN when there is one; if that gives no cover, falls
     * back to the cover URL from the metadata, then to the book's own cover URL.
     */
    private void enrich(UUID bookId, String isbn, String coverUrl) {
        BookMetadata metadata = null;
        byte[] coverData = null;
        if (isbn != null && !isbn.isEmpty()) {
            metadata = fetcher.fetchByIsbn(isbn);
            coverData = fetcher.fetchCoverByIsbn(isbn);
            if (coverData == null && metadata != null && metadata.getCoverUrl() != null) {
                coverData = fetcher.fetchCoverByUrl(metadata.getCoverUrl());
            }
        }
        if (coverData == null && coverUrl != null && !coverUrl.isBlank()) {
            coverData = fetcher.fetchCoverByUrl(coverUrl);
        }
        if (metadata != null || coverData != null) {
            repository.applyMetadata(bookId, metadata, coverData);
        }
    }

    @Override
    public int reEnrichAll(List<Book> books) {
        // Sort: null-title first (stuck books), then by createdAt
        List<Book> sorted = new ArrayList<>(books);
        sorted.sort(
            Comparator.comparing(
                (Book b) -> b.getTitle() != null
            ).thenComparing(
                b -> // false (null) before true
                    b.getCreatedAt() != null
                        ? b.getCreatedAt()
                        : Instant.EPOCH
            )
        );

        int count = sorted.size();
        executor.submit(() -> {
            for (int i = 0; i < sorted.size(); i++) {
                Book book = sorted.get(i);
                boolean hasIsbn = book.getIsbn() != null && !book.getIsbn().isEmpty();
                try {
                    enrich(book.getId(), book.getIsbn(), book.getCoverUrl());
                    logger.info("Re-enriched: {} ({}/{})",
                        hasIsbn ? book.getIsbn() : book.getId(), i + 1, sorted.size());
                } catch (Exception e) {
                    logger.error("Re-enrichment failed for book {} (ISBN {})", book.getId(), book.getIsbn(), e);
                }
                // Rate-limit between books (except after last)
                if (i < sorted.size() - 1) {
                    try {
                        Thread.sleep(hasIsbn ? RE_ENRICH_DELAY_MS : COVER_ONLY_DELAY_MS);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        break;
                    }
                }
            }
            logger.info("Re-enrichment complete.");
        });
        return count;
    }

    public void shutdown() {
        executor.shutdown();
        try {
            if (!executor.awaitTermination(10, TimeUnit.SECONDS)) {
                executor.shutdownNow();
            }
        } catch (InterruptedException e) {
            executor.shutdownNow();
        }
    }
}
