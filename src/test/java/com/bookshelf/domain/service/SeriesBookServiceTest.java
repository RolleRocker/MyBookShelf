package com.bookshelf.domain.service;

import static org.junit.jupiter.api.Assertions.*;

import com.bookshelf.adapter.out.persistence.InMemoryBookRepository;
import com.bookshelf.adapter.out.persistence.InMemorySeriesBookRepository;
import com.bookshelf.adapter.out.persistence.InMemorySeriesRepository;
import com.bookshelf.domain.exception.BookValidationException;
import com.bookshelf.domain.exception.SeriesNotFoundException;
import com.bookshelf.domain.model.Book;
import com.bookshelf.domain.model.BookFormat;
import com.bookshelf.domain.model.ReadStatus;
import com.bookshelf.domain.model.SeriesBookView;
import com.bookshelf.domain.model.SuggestionGroup;
import com.bookshelf.domain.port.out.SeriesBookCoverLoader;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class SeriesBookServiceTest {

    private CountingBooks books;
    private InMemorySeriesBookRepository repo;
    private SeriesBookService service;
    private final List<Object[]> loads = new ArrayList<>();

    @BeforeEach
    void setUp() {
        books = new CountingBooks();
        repo = new InMemorySeriesBookRepository();
        SeriesService series = new SeriesService(books, new InMemorySeriesRepository(), repo);
        SeriesBookCoverLoader loader = new SeriesBookCoverLoader() {
            @Override public boolean accepts(String url) { return !url.contains("bad.test"); }
            @Override public void loadCoverAsync(UUID id, String url) { loads.add(new Object[] {id, url}); }
        };
        Clock clock = Clock.fixed(Instant.parse("2026-12-15T12:00:00Z"), ZoneOffset.UTC);
        service = new SeriesBookService(books, repo, series, loader, clock);
    }

    /** Counts findAll calls: each one loads every cover in production. */
    static class CountingBooks extends InMemoryBookRepository {
        int findAllCalls;
        @Override public List<Book> findAll() { findAllCalls++; return super.findAll(); }
    }

    @Test
    void suggestionsUpsertAndListLoadTheLibraryOnce() {
        for (String s : new String[] {"A", "B", "C", "D"}) {
            own(s, 1.0);
            service.upsert(s, f("number", 2, "title", "x"));
        }
        books.findAllCalls = 0;
        assertEquals(4, service.suggestions(null, null).size());
        assertEquals(1, books.findAllCalls);
        books.findAllCalls = 0;
        service.upsert("B", f("number", 3, "title", "y"));
        assertEquals(1, books.findAllCalls);
        books.findAllCalls = 0;
        service.listForSeries("B");
        assertEquals(1, books.findAllCalls);
    }

    @Test
    void upsertReportsOwnedNumber() {
        own("Cradle", 1.0);
        assertTrue(service.upsert("Cradle", f("number", 1, "title", "A")).owned);
        assertFalse(service.upsert("Cradle", f("number", 2, "title", "B")).owned);
    }

    @Test
    void rejectsCoverUrlOnDisallowedHostOrHttp() {
        own("Cradle", 1.0);
        assertThrows(BookValidationException.class,
                () -> service.upsert("Cradle", f("number", 5, "coverUrl", "https://bad.test/a.jpg")));
        assertThrows(BookValidationException.class,
                () -> service.upsert("Cradle", f("number", 5, "coverUrl", "http://x/a.jpg")));
        assertTrue(repo.findAll().isEmpty());
    }

    @Test
    void sameCoverUrlRetriesLoadWhileThereIsNoCover() {
        own("Cradle", 1.0);
        service.upsert("Cradle", f("number", 5, "coverUrl", "https://x/a.jpg"));
        SeriesBookView v = service.upsert("Cradle", f("number", 5, "coverUrl", "https://x/a.jpg"));
        assertEquals(2, loads.size());
        assertEquals("https://x/a.jpg", v.coverUrl);
    }

    private Book own(String series, Double number) {
        return own(series, number, "Author", null);
    }

    private Book own(String series, Double number, String author, byte[] cover) {
        return books.save(Book.builder().id(UUID.randomUUID()).title("T" + number).author(author)
                .series(series).seriesNumber(number).readStatus(ReadStatus.WANT_TO_READ)
                .format(BookFormat.EBOOK).coverData(cover).build());
    }

    private static Map<String, Object> f(Object... kv) {
        Map<String, Object> m = new HashMap<>();
        for (int i = 0; i < kv.length; i += 2) m.put((String) kv[i], kv[i + 1]);
        return m;
    }

    @Test
    void upsertCreatesThenUpdatesSameNumber() {
        own("Cradle", 1.0);
        service.upsert("Cradle", f("number", 11, "title", "A"));
        SeriesBookView v = service.upsert("Cradle", f("number", 11, "releaseNote", "soon"));
        assertEquals(1, repo.findAll().size());
        assertEquals("A", v.title);
        assertEquals("soon", v.releaseNote);
    }

    @Test
    void explicitNullClearsField() {
        own("Cradle", 1.0);
        service.upsert("Cradle", f("number", 11, "title", "A"));
        SeriesBookView v = service.upsert("Cradle", f("number", 11, "title", null));
        assertNull(v.title);
    }

    @Test
    void upsertRequiresSeriesInLibrary() {
        assertThrows(SeriesNotFoundException.class, () -> service.upsert("Nope", f("number", 1)));
    }

    @Test
    void upsertStoresLibraryDisplayName() {
        own("Cradle", 1.0);
        assertEquals("Cradle", service.upsert(" cradle ", f("number", 2)).series);
    }

    @Test
    void numberIsRequiredAndInRange() {
        own("Cradle", 1.0);
        assertThrows(BookValidationException.class, () -> service.upsert("Cradle", f()));
        assertThrows(BookValidationException.class, () -> service.upsert("Cradle", f("number", -1)));
        assertThrows(BookValidationException.class, () -> service.upsert("Cradle", f("number", 10000)));
        assertThrows(BookValidationException.class, () -> service.upsert("Cradle", f("number", "3")));
        assertThrows(BookValidationException.class, () -> service.upsert("Cradle", f("number", 1.234)));
        assertEquals(2.5, service.upsert("Cradle", f("number", 2.5)).number);
    }

    @Test
    void rejectsUnsafeUrls() {
        own("Cradle", 1.0);
        for (String u : new String[] {"http://x", "javascript:alert(1)"})
            assertThrows(BookValidationException.class, () -> service.upsert("Cradle", f("number", 5, "url", u)));
        for (String u : new String[] {"file:///etc/passwd", "javascript:x"})
            assertThrows(BookValidationException.class, () -> service.upsert("Cradle", f("number", 5, "coverUrl", u)));
        assertTrue(repo.findAll().isEmpty());
    }

    @Test
    void rejectsOverlongTextAndBadDate() {
        own("Cradle", 1.0);
        assertThrows(BookValidationException.class, () -> service.upsert("Cradle", f("number", 5, "title", "x".repeat(501))));
        assertThrows(BookValidationException.class, () -> service.upsert("Cradle", f("number", 5, "releaseNote", "x".repeat(201))));
        assertThrows(BookValidationException.class, () -> service.upsert("Cradle", f("number", 5, "releaseDate", "2026-13-01")));
        assertTrue(repo.findAll().isEmpty());
    }

    @Test
    void coverUrlChangeTriggersLoadAndClearsOldCover() {
        own("Cradle", 1.0);
        SeriesBookView v = service.upsert("Cradle", f("number", 5, "coverUrl", "https://x/a.jpg"));
        assertEquals(1, loads.size());
        assertEquals(v.id, loads.get(0)[0]);
        assertEquals("https://x/a.jpg", loads.get(0)[1]);
        repo.saveCover(v.id, new byte[] {1});
        service.upsert("Cradle", f("number", 5, "coverUrl", "https://x/a.jpg"));
        assertEquals(1, loads.size()); // has a cover now: no retry
        assertTrue(repo.findCover(v.id).isPresent());
        service.upsert("Cradle", f("number", 5, "coverUrl", "https://x/b.jpg"));
        assertEquals(2, loads.size());
        assertTrue(repo.findCover(v.id).isEmpty());
    }

    @Test
    void ownedBookIsNotSuggestedRegardlessOfFormatCaseAndDecimal() {
        own("Cradle", 2.5);
        own(" cradle ", 3.0);
        service.upsert("Cradle", f("number", 2.5));
        service.upsert("Cradle", f("number", 3));
        service.upsert("Cradle", f("number", 4));
        List<SuggestionGroup> g = service.suggestions(null, null);
        assertEquals(1, g.size());
        assertEquals(1, g.get(0).books.size());
        assertEquals(4.0, g.get(0).books.get(0).number);
    }

    @Test
    void upcomingRules() {
        own("S", 1.0);
        service.upsert("S", f("number", 2, "releaseDate", "2026-12-16"));
        service.upsert("S", f("number", 3, "releaseDate", "2026-12-15"));
        service.upsert("S", f("number", 4, "releaseNote", "fall"));
        service.upsert("S", f("number", 5));
        Map<Double, Boolean> up = new HashMap<>();
        for (SeriesBookView v : service.suggestions(null, null).get(0).books) up.put(v.number, v.upcoming);
        assertTrue(up.get(2.0));
        assertFalse(up.get(3.0));
        assertTrue(up.get(4.0));
        assertFalse(up.get(5.0));
    }

    @Test
    void suggestionsGroupedAndOrdered() {
        own("Beta", 1.0);
        own("alpha", 1.0);
        own("Zeta", 1.0);
        service.upsert("Beta", f("number", 3));
        service.upsert("Beta", f("number", 2, "releaseNote", "soon"));
        service.upsert("alpha", f("number", 2, "releaseNote", "soon"));
        service.upsert("Zeta", f("number", 2));
        List<SuggestionGroup> g = service.suggestions(null, null);
        assertEquals(List.of("Beta", "Zeta", "alpha"), g.stream().map(x -> x.series).toList());
        assertEquals(List.of(2.0, 3.0), g.get(0).books.stream().map(b -> b.number).toList());
        assertEquals(1, g.get(0).outCount);
        assertEquals(1, g.get(0).upcomingCount);
        List<SuggestionGroup> out = service.suggestions("out", null);
        assertEquals(List.of("Beta", "Zeta"), out.stream().map(x -> x.series).toList());
        assertEquals(1, out.get(0).books.size());
        assertEquals(0, out.get(0).upcomingCount);
        assertEquals(1, service.suggestions(null, " beta ").size());
        assertThrows(IllegalArgumentException.class, () -> service.suggestions("bogus", null));
    }

    @Test
    void groupHeaderFields() {
        own("S", 1.0, "X", null);
        own("S", 2.0, "Y", new byte[] {1});
        Book third = own("S", 3.0, "Y", new byte[] {2});
        own("S", 4.0, "Y", null);
        service.upsert("S", f("number", 9));
        SuggestionGroup g = service.suggestions(null, null).get(0);
        assertEquals("Y", g.author);
        assertEquals(third.getId(), g.coverBookId);
        assertEquals(new SeriesService(books, new InMemorySeriesRepository()).find("S").get().statusText, g.statusText);
    }

    @Test
    void listForSeriesMarksOwned() {
        own("S", 1.0);
        service.upsert("S", f("number", 1));
        service.upsert("S", f("number", 2));
        List<SeriesBookView> l = service.listForSeries("s");
        assertEquals(2, l.size());
        assertTrue(l.get(0).owned);
        assertFalse(l.get(1).owned);
        assertThrows(SeriesNotFoundException.class, () -> service.listForSeries("none"));
    }
}
