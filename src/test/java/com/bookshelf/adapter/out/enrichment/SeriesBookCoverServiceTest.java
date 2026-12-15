package com.bookshelf.adapter.out.enrichment;

import static org.junit.jupiter.api.Assertions.*;

import com.bookshelf.adapter.out.persistence.InMemorySeriesBookRepository;
import com.bookshelf.domain.model.BookMetadata;
import com.bookshelf.domain.model.SeriesBook;
import com.bookshelf.domain.port.out.BookMetadataFetcher;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class SeriesBookCoverServiceTest {

    private static final String URL = "https://example.com/c.jpg";

    private InMemorySeriesBookRepository repo;
    private SeriesBook row;
    private byte[] served;
    private String requested;
    private SeriesBookCoverService service;

    @BeforeEach
    void setUp() {
        repo = new InMemorySeriesBookRepository();
        row = new SeriesBook();
        row.setSeriesName("Cradle");
        row.setNumber(13);
        row.setCoverUrl(URL);
        row = repo.save(row);
        BookMetadataFetcher fetcher = new BookMetadataFetcher() {
            @Override public BookMetadata fetchByIsbn(String isbn) { return null; }
            @Override public byte[] fetchCoverByIsbn(String isbn) { return null; }
            @Override public byte[] fetchCoverByUrl(String url) { requested = url; return served; }
        };
        service = new SeriesBookCoverService(repo, fetcher);
    }

    @AfterEach
    void tearDown() {
        service.shutdown(); // waits for queued work
    }

    @Test
    void acceptsOnlyHttpsAllowlistedHosts() {
        assertTrue(service.accepts("https://m.media-amazon.com/images/I/x.jpg"));
        assertTrue(service.accepts("https://covers.openlibrary.org/b/id/1-L.jpg"));
        assertFalse(service.accepts("https://example.com/c.jpg"));
        assertFalse(service.accepts("http://covers.openlibrary.org/b/id/1-L.jpg"));
        assertFalse(service.accepts("not a url"));
    }

    @Test
    void storesRealCover() {
        served = new byte[2048];
        service.loadCoverAsync(row.getId(), URL);
        service.shutdown();
        assertEquals(URL, requested);
        assertTrue(repo.findCover(row.getId()).isPresent());
    }

    @Test
    void placeholderIsNotStored() {
        served = new byte[100];
        service.loadCoverAsync(row.getId(), URL);
        service.shutdown();
        assertTrue(repo.findCover(row.getId()).isEmpty());
    }

    @Test
    void nullIsNotStored() {
        served = null;
        service.loadCoverAsync(row.getId(), URL);
        service.shutdown();
        assertTrue(repo.findCover(row.getId()).isEmpty());
    }
}
