package com.bookshelf.adapter.out.enrichment;

import com.bookshelf.domain.port.out.BookMetadataFetcher;
import com.bookshelf.domain.port.out.SeriesBookCoverLoader;
import com.bookshelf.domain.port.out.SeriesBookRepository;

import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * Downloads known-book covers in the background. The download goes only through the
 * {@link BookMetadataFetcher} (https only, host allowlist, redirect re-checks, size cap).
 */
public class SeriesBookCoverService implements SeriesBookCoverLoader {

    private static final org.slf4j.Logger logger = org.slf4j.LoggerFactory.getLogger(SeriesBookCoverService.class);

    /** Same threshold as OpenLibraryClient: smaller images are placeholders. */
    private static final int MIN_COVER_BYTES = 1024;

    private final SeriesBookRepository repository;
    private final BookMetadataFetcher fetcher;
    private final ExecutorService executor = Executors.newSingleThreadExecutor();

    public SeriesBookCoverService(SeriesBookRepository repository, BookMetadataFetcher fetcher) {
        this.repository = repository;
        this.fetcher = fetcher;
    }

    @Override
    public boolean accepts(String coverUrl) {
        return coverUrl != null && OpenLibraryClient.isAllowedImageUrl(coverUrl);
    }

    @Override
    public void loadCoverAsync(UUID seriesBookId, String coverUrl) {
        executor.submit(() -> {
            try {
                byte[] data = fetcher.fetchCoverByUrl(coverUrl);
                if (data == null || data.length < MIN_COVER_BYTES) return;
                // The row may have been deleted or given another cover URL meanwhile.
                var row = repository.findById(seriesBookId);
                if (row.isEmpty() || !coverUrl.equals(row.get().getCoverUrl())) return;
                repository.saveCover(seriesBookId, data);
            } catch (Exception e) {
                logger.error("Cover download failed for series book {}", seriesBookId, e);
            }
        });
    }

    public void shutdown() {
        executor.shutdown();
        try {
            if (!executor.awaitTermination(10, TimeUnit.SECONDS)) executor.shutdownNow();
        } catch (InterruptedException e) {
            executor.shutdownNow();
        }
    }
}
