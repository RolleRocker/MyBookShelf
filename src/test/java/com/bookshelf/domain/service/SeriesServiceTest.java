package com.bookshelf.domain.service;

import static org.junit.jupiter.api.Assertions.*;

import com.bookshelf.adapter.out.persistence.InMemoryBookRepository;
import com.bookshelf.adapter.out.persistence.InMemorySeriesRepository;
import com.bookshelf.domain.exception.BookValidationException;
import com.bookshelf.domain.exception.SeriesNotFoundException;
import com.bookshelf.domain.model.Book;
import com.bookshelf.domain.model.BookFormat;
import com.bookshelf.domain.model.ReadStatus;
import com.bookshelf.domain.model.Series;
import com.bookshelf.domain.model.SeriesOverview;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class SeriesServiceTest {

    /** Keeps insertion order so "first book" is well defined. */
    private static class OrderedBookRepository extends InMemoryBookRepository {
        private final List<Book> order = new ArrayList<>();

        @Override
        public Book save(Book book) {
            order.add(book);
            return super.save(book);
        }

        @Override
        public List<Book> findAll() {
            return new ArrayList<>(order);
        }
    }

    private OrderedBookRepository books;
    private InMemorySeriesRepository stored;
    private SeriesService service;

    @BeforeEach
    void setUp() {
        books = new OrderedBookRepository();
        stored = new InMemorySeriesRepository();
        service = new SeriesService(books, stored);
    }

    private Book add(String series, Double number, ReadStatus status) {
        return add(series, number, status, "Book " + number);
    }

    private Book add(String series, Double number, ReadStatus status, String title) {
        Book b = Book.builder().id(UUID.randomUUID()).title(title).author("A").series(series)
                .seriesNumber(number).readStatus(status).format(BookFormat.AUDIOBOOK).build();
        return books.save(b);
    }

    private SeriesOverview only(String name) {
        return service.find(name).orElseThrow();
    }

    @Test
    void groupsCaseAndWhitespaceInsensitively() {
        add("Cradle", 1.0, ReadStatus.FINISHED);
        add(" cradle ", 2.0, ReadStatus.FINISHED);
        add("cradle", 3.0, ReadStatus.FINISHED);

        List<SeriesOverview> all = service.overview(false);
        assertEquals(1, all.size());
        assertEquals("cradle", all.get(0).name, "most common spelling wins");
        assertEquals(3, all.get(0).books.size());
    }

    @Test
    void displayNameTieUsesFirstBook() {
        add(" Cradle ", 1.0, ReadStatus.FINISHED);
        add("cradle", 2.0, ReadStatus.FINISHED);
        assertEquals("Cradle", service.overview(false).get(0).name);
    }

    @Test
    void booksSortedByNumberThenTitle() {
        add("S", 2.0, ReadStatus.FINISHED, "Two");
        add("S", null, ReadStatus.FINISHED, "None");
        add("S", 1.0, ReadStatus.FINISHED, "One");

        List<Double> numbers = only("S").books.stream().map(SeriesOverview.BookRef::seriesNumber).toList();
        assertEquals(java.util.Arrays.asList(1.0, 2.0, null), numbers);
    }

    @Test
    void statusTextCollapsesRanges() {
        for (int i = 1; i <= 8; i++) add("S", (double) i, ReadStatus.FINISHED);
        add("S", 10.0, ReadStatus.FINISHED);
        add("S", 11.0, ReadStatus.READING);

        SeriesOverview o = only("S");
        assertEquals("Books 1–8, 10 finished · 9 missing · 11 reading", o.statusText);
        assertEquals(List.of(9), o.missing);
    }

    @Test
    void fractionalNumbersNeverCountAsMissing() {
        add("S", 0.5, ReadStatus.FINISHED);
        add("S", 1.0, ReadStatus.FINISHED);
        add("S", 3.0, ReadStatus.FINISHED);

        SeriesOverview o = only("S");
        assertEquals(List.of(2), o.missing);
        assertEquals("Books 0.5, 1, 3 finished · 2 missing", o.statusText);
    }

    @Test
    void singleBookUsesSingular() {
        add("S", 1.0, ReadStatus.FINISHED);
        assertEquals("Book 1 finished", only("S").statusText);
    }

    @Test
    void unnumberedBooksAreCounted() {
        add("S", null, ReadStatus.FINISHED);
        add("S", null, ReadStatus.WANT_TO_READ);

        SeriesOverview o = only("S");
        assertEquals(2, o.unnumbered);
        assertEquals("2 unnumbered", o.statusText);

        add("S", 1.0, ReadStatus.FINISHED);
        assertTrue(only("S").statusText.endsWith("2 unnumbered"));
    }

    @Test
    void activeWhenAnythingLeftOrUpcoming() {
        add("Done", 1.0, ReadStatus.FINISHED);
        add("Done", 2.0, ReadStatus.DNF);
        assertFalse(only("Done").active);

        add("Todo", 1.0, ReadStatus.FINISHED);
        add("Todo", 2.0, ReadStatus.WANT_TO_READ);
        assertTrue(only("Todo").active);

        add("Soon", 1.0, ReadStatus.FINISHED);
        Series s = new Series("soon");
        s.setUpcoming("Book 2 in May");
        stored.upsert(s);
        assertTrue(only("Soon").active);

        add("Gap", 1.0, ReadStatus.FINISHED);
        add("Gap", 3.0, ReadStatus.FINISHED);
        assertTrue(only("Gap").active);
    }

    @Test
    void overviewActiveOnlyFiltersInactive() {
        add("Done", 1.0, ReadStatus.FINISHED);
        add("Active", 1.0, ReadStatus.READING);

        assertEquals(2, service.overview(false).size());
        List<SeriesOverview> active = service.overview(true);
        assertEquals(1, active.size());
        assertEquals("Active", active.get(0).name);
    }

    @Test
    void overviewSortedByNameIgnoringCase() {
        add("banana", 1.0, ReadStatus.FINISHED);
        add("Cherry", 1.0, ReadStatus.FINISHED);
        add("apple", 1.0, ReadStatus.FINISHED);
        assertEquals(List.of("apple", "banana", "Cherry"),
                service.overview(false).stream().map(o -> o.name).toList());
    }

    @Test
    void storedFieldsJoinByKey() {
        add("Cradle", 1.0, ReadStatus.FINISHED);
        Series s = new Series("CRADLE");
        s.setLatestReleased("Bok 12");
        s.setCheckedAt(LocalDate.of(2026, 1, 2));
        stored.upsert(s);

        SeriesOverview o = only("Cradle");
        assertEquals("Bok 12", o.latestReleased);
        assertEquals("2026-01-02", o.checkedAt);
    }

    @Test
    void updateIsPartialAndValidates() {
        add("Cradle", 1.0, ReadStatus.FINISHED);

        service.update("Cradle", Map.of("upcoming", "Book 2"));
        SeriesOverview o = service.update("cradle", Map.of("notes", "n"));
        assertEquals("Book 2", o.upcoming);
        assertEquals("n", o.notes);

        Map<String, Object> clear = new HashMap<>();
        clear.put("upcoming", null);
        assertNull(service.update("Cradle", clear).upcoming);

        assertThrows(BookValidationException.class,
                () -> service.update("Cradle", Map.of("latestReleased", "x".repeat(501))));
        BookValidationException e = assertThrows(BookValidationException.class,
                () -> service.update("Cradle", Map.of("checkedAt", "2026-13-01")));
        assertEquals("checkedAt must be a date (YYYY-MM-DD)", e.getMessage());
        assertEquals("2026-05-01", service.update("Cradle", Map.of("checkedAt", "2026-05-01")).checkedAt);
    }

    @Test
    void updateUnknownSeriesThrowsNotFound() {
        assertThrows(SeriesNotFoundException.class, () -> service.update("Nope", Map.of("notes", "x")));
    }

    @Test
    void renameRejectsBlankAndTooLongNames() {
        add("Cradle", 1.0, ReadStatus.FINISHED);
        assertThrows(BookValidationException.class, () -> service.update("Cradle", Map.of("name", "  ")));
        assertThrows(BookValidationException.class, () -> service.update("Cradle", Map.of("name", "x".repeat(201))));
        assertEquals("Cradle", books.findAll().get(0).getSeries());
    }

    @Test
    void renameUpdatesEveryBookAndMovesStoredRow() {
        Book a = add("Cradle", 1.0, ReadStatus.FINISHED);
        a.setReview("keep me");
        Book b = add(" cradle ", 2.0, ReadStatus.READING);
        Series s = new Series("Cradle");
        s.setNotes("notes");
        stored.upsert(s);

        SeriesOverview o = service.update("Cradle", Map.of("name", " Cradle Saga "));

        assertEquals("Cradle Saga", o.name);
        assertEquals("notes", o.notes);
        assertEquals("Cradle Saga", books.findById(a.getId()).orElseThrow().getSeries());
        assertEquals("Cradle Saga", books.findById(b.getId()).orElseThrow().getSeries());
        assertEquals("keep me", books.findById(a.getId()).orElseThrow().getReview());
        assertEquals(BookFormat.AUDIOBOOK, books.findById(a.getId()).orElseThrow().getFormat());
        assertTrue(stored.findByName("Cradle Saga").isPresent());
        assertTrue(stored.findByName("Cradle").isEmpty());
        assertTrue(service.find("Cradle").isEmpty());
    }

    @Test
    void renameChangingOnlyCaseKeepsStoredRow() {
        add("cradle", 1.0, ReadStatus.FINISHED);
        Series s = new Series("cradle");
        s.setNotes("notes");
        stored.upsert(s);

        SeriesOverview o = service.update("cradle", Map.of("name", "Cradle"));
        assertEquals("Cradle", o.name);
        assertEquals("notes", o.notes);
        assertEquals(1, stored.findAll().size());
        assertEquals("Cradle", stored.findAll().get(0).getName());
    }

    @Test
    void renameOntoExistingSeriesKeepsTargetFields() {
        add("Old", 1.0, ReadStatus.FINISHED);
        add("New", 2.0, ReadStatus.FINISHED);
        Series src = new Series("Old");
        src.setLatestReleased("src latest");
        src.setUpcoming("src upcoming");
        src.setNotes("src notes");
        stored.upsert(src);
        Series target = new Series("New");
        target.setLatestReleased("target latest");
        stored.upsert(target);

        SeriesOverview o = service.update("Old", Map.of("name", "New"));

        assertEquals("New", o.name);
        assertEquals(2, o.books.size());
        assertEquals("target latest", o.latestReleased);
        assertEquals("src upcoming", o.upcoming);
        assertEquals("src notes", o.notes);
        assertTrue(stored.findByName("Old").isEmpty());
        assertEquals(1, stored.findAll().size());
    }

    @Test
    void renameOntoExistingSeriesIgnoresRequestFieldsThatTargetAlreadyHas() {
        add("Old", 1.0, ReadStatus.FINISHED);
        add("New", 2.0, ReadStatus.FINISHED);
        Series target = new Series("New");
        target.setLatestReleased("target latest");
        target.setNotes("target notes");
        stored.upsert(target);

        Map<String, Object> req = new java.util.HashMap<>();
        req.put("name", "New");
        req.put("latestReleased", "request latest");
        req.put("notes", null);
        req.put("upcoming", "request upcoming");
        SeriesOverview o = service.update("Old", req);

        assertEquals("target latest", o.latestReleased);
        assertEquals("target notes", o.notes);
        assertEquals("request upcoming", o.upcoming);
    }

    @Test
    void renameMovesKnownBooksAndTargetWinsOnClash() {
        com.bookshelf.adapter.out.persistence.InMemorySeriesBookRepository kb =
                new com.bookshelf.adapter.out.persistence.InMemorySeriesBookRepository();
        SeriesService svc = new SeriesService(books, stored, kb);
        add("A", 1.0, ReadStatus.FINISHED);
        add("B", 1.0, ReadStatus.FINISHED);
        known(kb, "A", 1, "a1");
        known(kb, "A", 2, "a2");
        known(kb, "B", 2, "b2");
        svc.update("A", Map.of("name", "B"));
        assertEquals(2, kb.findBySeries("B").size());
        assertEquals("a1", kb.findBySeriesAndNumber("B", 1).get().getTitle());
        assertEquals("b2", kb.findBySeriesAndNumber("B", 2).get().getTitle());
        assertTrue(kb.findBySeries("A").isEmpty());
    }

    private static void known(com.bookshelf.adapter.out.persistence.InMemorySeriesBookRepository kb,
                              String series, double n, String title) {
        com.bookshelf.domain.model.SeriesBook b = new com.bookshelf.domain.model.SeriesBook();
        b.setSeriesName(series);
        b.setNumber(n);
        b.setTitle(title);
        kb.save(b);
    }
}
