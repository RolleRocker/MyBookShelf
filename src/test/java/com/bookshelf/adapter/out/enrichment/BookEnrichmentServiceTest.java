package com.bookshelf.adapter.out.enrichment;

import static org.junit.jupiter.api.Assertions.*;

import com.bookshelf.adapter.out.persistence.InMemoryBookRepository;
import com.bookshelf.domain.model.Book;
import com.bookshelf.domain.model.BookMetadata;
import com.bookshelf.domain.model.ReadStatus;
import com.bookshelf.domain.port.out.BookMetadataFetcher;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Books without an ISBN (e.g. imported audiobooks) get their cover from the stored coverUrl. */
class BookEnrichmentServiceTest {

    private static final String ISBN = "9780441013593";
    private static final String AUDIBLE_COVER = "https://m.media-amazon.com/images/I/51xXkcoDpzL._SL500_.jpg";
    private static final byte[] JPEG = {1, 2, 3};

    /** Serves covers by URL and records every lookup; nothing for ISBNs. */
    private static class FakeFetcher implements BookMetadataFetcher {
        final Map<String, byte[]> coversByUrl = new HashMap<>();
        final List<String> isbnLookups = new ArrayList<>();
        final List<String> urlLookups = new ArrayList<>();

        @Override
        public BookMetadata fetchByIsbn(String isbn) {
            isbnLookups.add(isbn);
            return null;
        }

        @Override
        public byte[] fetchCoverByIsbn(String isbn) {
            return null;
        }

        @Override
        public byte[] fetchCoverByUrl(String url) {
            urlLookups.add(url);
            return coversByUrl.get(url);
        }
    }

    private InMemoryBookRepository repository;
    private FakeFetcher fetcher;
    private BookEnrichmentService service;

    @BeforeEach
    void setUp() {
        repository = new InMemoryBookRepository();
        fetcher = new FakeFetcher();
        fetcher.coversByUrl.put(AUDIBLE_COVER, JPEG);
        service = new BookEnrichmentService(repository, fetcher);
    }

    private Book saved(String isbn, String coverUrl) {
        Book b = new Book();
        b.setId(UUID.randomUUID());
        b.setTitle("Title");
        b.setAuthor("Author");
        b.setIsbn(isbn);
        b.setCoverUrl(coverUrl);
        b.setReadStatus(ReadStatus.WANT_TO_READ);
        return repository.save(b);
    }

    private byte[] coverOf(Book b) {
        return repository.findById(b.getId()).orElseThrow().getCoverData();
    }

    @Test
    void bookWithoutIsbnGetsCoverFromItsCoverUrl() {
        Book audiobook = saved(null, AUDIBLE_COVER);

        service.enrichBookAsync(audiobook.getId(), null, AUDIBLE_COVER);
        service.shutdown();

        assertArrayEquals(JPEG, coverOf(audiobook));
        assertTrue(fetcher.isbnLookups.isEmpty(), "no ISBN, so no metadata lookup");
    }

    @Test
    void bookWithIsbnFallsBackToItsOwnCoverUrl() {
        Book b = saved(ISBN, AUDIBLE_COVER);

        service.enrichBookAsync(b.getId(), ISBN, AUDIBLE_COVER);
        service.shutdown();

        assertEquals(List.of(ISBN), fetcher.isbnLookups);
        assertArrayEquals(JPEG, coverOf(b));
    }

    @Test
    void batchDownloadsCoversForBooksWithOnlyACoverUrl() {
        String otherCover = "https://m.media-amazon.com/images/I/519KZlOwdLL._SL500_.jpg";
        fetcher.coversByUrl.put(otherCover, new byte[] {4, 5});
        Book first = saved(null, AUDIBLE_COVER);
        Book second = saved(null, otherCover);

        assertEquals(2, service.reEnrichAll(List.of(first, second)));
        service.shutdown();

        assertArrayEquals(JPEG, coverOf(first));
        assertArrayEquals(new byte[] {4, 5}, coverOf(second));
        assertTrue(fetcher.isbnLookups.isEmpty());
    }

    @Test
    void replaceCoverOverwritesTheOldCover() {
        Book b = saved(null, AUDIBLE_COVER);
        repository.applyMetadata(b.getId(), null, new byte[] {9, 9});

        service.replaceCoverAsync(b.getId(), AUDIBLE_COVER);
        service.shutdown();

        assertArrayEquals(JPEG, coverOf(b));
    }

    @Test
    void failedReplaceKeepsTheOldCover() {
        Book b = saved(null, AUDIBLE_COVER);
        repository.applyMetadata(b.getId(), null, new byte[] {9, 9});

        service.replaceCoverAsync(b.getId(), "https://m.media-amazon.com/images/I/missing.jpg");
        service.shutdown();

        assertArrayEquals(new byte[] {9, 9}, coverOf(b));
    }

    @Test
    void failedCoverDownloadLeavesBookWithoutCover() {
        Book b = saved(null, "https://m.media-amazon.com/images/I/missing.jpg");

        service.enrichBookAsync(b.getId(), null, b.getCoverUrl());
        service.shutdown();

        assertNull(coverOf(b));
        assertEquals(List.of(b.getCoverUrl()), fetcher.urlLookups);
    }
}
