package com.bookshelf.adapter.out.persistence;

import static org.junit.jupiter.api.Assertions.*;

import com.bookshelf.domain.model.Book;
import com.bookshelf.domain.model.BookFormat;
import com.bookshelf.domain.model.ReadStatus;
import com.bookshelf.domain.model.Series;
import com.bookshelf.domain.model.SeriesOverview;
import com.bookshelf.domain.service.BookService;
import com.bookshelf.domain.service.SeriesService;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.Instant;
import java.time.LocalDate;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * Runs the real JDBC repositories and the real migrations against a throwaway PostgreSQL container.
 * Skipped (not failed) when Docker is unavailable.
 */
@Testcontainers(disabledWithoutDocker = true)
class JdbcFormatSeriesTest {

    @Container
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

    static DatabaseConfig db;
    static JdbcBookRepository books;
    static JdbcSeriesRepository seriesRepo;

    @BeforeAll
    static void setUp() {
        db = new DatabaseConfig(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
        db.runMigrations();
        books = new JdbcBookRepository(db.getDataSource());
        seriesRepo = new JdbcSeriesRepository(db.getDataSource());
    }

    @AfterAll
    static void tearDown() {
        if (db != null) db.close();
    }

    @BeforeEach
    void clean() throws Exception {
        try (Connection c = db.getDataSource().getConnection(); Statement s = c.createStatement()) {
            s.execute("TRUNCATE books, series CASCADE");
        }
    }

    private static Book book(String title, BookFormat format, String series, Double number) {
        Book b = new Book();
        b.setId(UUID.randomUUID());
        b.setTitle(title);
        b.setAuthor("Author");
        b.setReadStatus(ReadStatus.WANT_TO_READ);
        b.setFormat(format);
        b.setSeries(series);
        b.setSeriesNumber(number);
        Instant now = Instant.now();
        b.setCreatedAt(now);
        b.setUpdatedAt(now);
        return b;
    }

    private static Book book(String title, String series, Double number, ReadStatus status) {
        Book b = book(title, null, series, number);
        b.setReadStatus(status);
        return b;
    }

    // ---- migrations ----

    private static Set<String> columns(String table) throws Exception {
        Set<String> cols = new HashSet<>();
        try (Connection c = db.getDataSource().getConnection();
             Statement s = c.createStatement();
             ResultSet rs = s.executeQuery(
                 "SELECT column_name FROM information_schema.columns WHERE table_name = '" + table + "'")) {
            while (rs.next()) cols.add(rs.getString(1));
        }
        return cols;
    }

    @Test
    void migrationsAreIdempotent() throws Exception {
        assertDoesNotThrow(db::runMigrations);
        assertDoesNotThrow(db::runMigrations);
        assertTrue(columns("books").containsAll(Set.of("format", "series", "series_number", "purchased_at")));
        assertTrue(columns("series").containsAll(
            Set.of("name_key", "name", "latest_released", "upcoming", "checked_at", "notes", "updated_at")));
    }

    @Test
    void textFieldsAtTheirValidationLimitRoundTrip() {
        Book b = book("t".repeat(BookService.MAX_TITLE_LENGTH), BookFormat.PRINT, null, null);
        b.setAuthor("a".repeat(BookService.MAX_AUTHOR_LENGTH));
        b.setPublisher("p".repeat(BookService.MAX_PUBLISHER_LENGTH));
        b.setCoverUrl("u".repeat(BookService.MAX_COVER_URL_LENGTH));
        books.save(b);
        Book r = books.findById(b.getId()).orElseThrow();
        assertEquals(b.getTitle(), r.getTitle());
        assertEquals(b.getAuthor(), r.getAuthor());
        assertEquals(b.getPublisher(), r.getPublisher());
        assertEquals(b.getCoverUrl(), r.getCoverUrl());
    }

    @Test
    void migrationWidensAnExistingTableAndKeepsItsRows() throws Exception {
        Book old = book("Old title", BookFormat.PRINT, null, null);
        books.save(old);
        try (Connection c = db.getDataSource().getConnection(); Statement s = c.createStatement()) {
            s.execute("ALTER TABLE books ALTER COLUMN title TYPE VARCHAR(255), "
                + "ALTER COLUMN author TYPE VARCHAR(255), ALTER COLUMN publisher TYPE VARCHAR(255), "
                + "ALTER COLUMN cover_url TYPE VARCHAR(512)");
        }
        db.runMigrations();
        assertEquals("Old title", books.findById(old.getId()).orElseThrow().getTitle());
        textFieldsAtTheirValidationLimitRoundTrip();
    }

    // ---- JdbcBookRepository ----

    @Test
    void saveAndFindRoundTripsFormatAndSeries() {
        Book b = book("Unsouled", BookFormat.AUDIOBOOK, "Cradle", 10.0);
        books.save(b);
        Book r = books.findById(b.getId()).orElseThrow();
        assertEquals(BookFormat.AUDIOBOOK, r.getFormat());
        assertEquals("Cradle", r.getSeries());
        assertEquals(10.0, r.getSeriesNumber());
    }

    @Test
    void purchasedAtRoundTripsThroughSaveAndUpdate() {
        Book b = book("Bought", BookFormat.AUDIOBOOK, "S", 1.0);
        b.setPurchasedAt("2020-02-29");
        books.save(b);
        assertEquals("2020-02-29", books.findById(b.getId()).orElseThrow().getPurchasedAt());
        b.setPurchasedAt(null);
        books.update(b.getId(), b, Set.of("purchasedAt"));
        assertNull(books.findById(b.getId()).orElseThrow().getPurchasedAt());
    }

    @Test
    void replaceCoverOverwritesAnExistingCover() {
        Book b = book("Covered", BookFormat.AUDIOBOOK, "S", 1.0);
        books.save(b);
        books.applyMetadata(b.getId(), null, new byte[] {1, 2});
        books.replaceCover(b.getId(), new byte[] {3, 4, 5});
        assertArrayEquals(new byte[] {3, 4, 5}, books.findById(b.getId()).orElseThrow().getCoverData());
    }

    @Test
    void fractionalSeriesNumberRoundTrips() {
        Book half = book("Half", BookFormat.PRINT, "S", 0.5);
        Book quarter = book("Quarter", BookFormat.PRINT, "S", 0.25);
        books.save(half);
        books.save(quarter);
        assertEquals(0.5, books.findById(half.getId()).orElseThrow().getSeriesNumber());
        assertEquals(0.25, books.findById(quarter.getId()).orElseThrow().getSeriesNumber());
    }

    @Test
    void nullFormatAndSeriesRoundTrip() {
        Book b = book("Plain", (BookFormat) null, null, null);
        books.save(b);
        Book r = books.findById(b.getId()).orElseThrow();
        assertNull(r.getFormat());
        assertNull(r.getSeries());
        assertNull(r.getSeriesNumber());
    }

    @Test
    void updateWritesFormatAndSeries() {
        Book b = book("Plain", (BookFormat) null, null, null);
        books.save(b);

        b.setFormat(BookFormat.EBOOK);
        b.setSeries("Arcane");
        b.setSeriesNumber(2.0);
        assertTrue(books.update(b.getId(), b, Set.of("format", "series", "seriesNumber")).isPresent());
        Book r = books.findById(b.getId()).orElseThrow();
        assertEquals(BookFormat.EBOOK, r.getFormat());
        assertEquals("Arcane", r.getSeries());
        assertEquals(2.0, r.getSeriesNumber());

        b.setFormat(null);
        b.setSeries(null);
        b.setSeriesNumber(null);
        books.update(b.getId(), b, Set.of("format", "series", "seriesNumber"));
        r = books.findById(b.getId()).orElseThrow();
        assertNull(r.getFormat());
        assertNull(r.getSeries());
        assertNull(r.getSeriesNumber());
    }

    @Test
    void listQueriesSkipCoverBytesButReportHasCover() {
        Book covered = book("Covered", BookFormat.PRINT, "S", 1.0);
        covered.setCoverData(new byte[] {1, 2, 3});
        Book bare = book("Bare", BookFormat.PRINT, "S", 2.0);
        books.save(covered);
        books.save(bare);

        for (List<Book> list : List.of(books.findAll(), books.findBySearch("a"), books.findByReadStatus(ReadStatus.WANT_TO_READ))) {
            for (Book b : list) {
                assertNull(b.getCoverData(), "list query loaded cover bytes for " + b.getTitle());
                assertEquals(b.getId().equals(covered.getId()), b.hasCover(), b.getTitle());
            }
        }
        assertArrayEquals(new byte[] {1, 2, 3}, books.findCover(covered.getId()).orElseThrow());
        assertTrue(books.findCover(bare.getId()).isEmpty());
        assertTrue(books.findCover(UUID.randomUUID()).isEmpty());
    }

    @Test
    void updateWritesOnlyTheNamedFieldsSoConcurrentChangesSurvive() {
        Book b = book(null, BookFormat.AUDIOBOOK, "S", 1.0);
        b.setIsbn("9780441172719");
        books.save(b);

        // A PUT reads the book, then enrichment and another edit land before it writes back.
        Book stale = books.findById(b.getId()).orElseThrow();
        books.applyMetadata(b.getId(), null, new byte[] {7, 7, 7});
        Book other = books.findById(b.getId()).orElseThrow();
        other.setReview("from another tab");
        books.update(b.getId(), other, Set.of("review"));

        stale.setRating(9);
        Book result = books.update(b.getId(), stale, Set.of("rating")).orElseThrow();

        Book r = books.findById(b.getId()).orElseThrow();
        assertEquals(9, r.getRating());
        assertEquals("from another tab", r.getReview());
        assertArrayEquals(new byte[] {7, 7, 7}, r.getCoverData());
        assertEquals("from another tab", result.getReview(), "update returns the stored row");
        assertTrue(result.hasCover());
    }

    @Test
    void updateCanClearTheCoverWhenAskedTo() {
        Book b = book("Covered", BookFormat.PRINT, "S", 1.0);
        b.setCoverData(new byte[] {1});
        books.save(b);
        b.setCoverData(null);
        books.update(b.getId(), b, Set.of("coverData"));
        assertTrue(books.findCover(b.getId()).isEmpty());
    }

    @Test
    void updateOfAMissingBookIsEmpty() {
        Book b = book("Ghost", BookFormat.PRINT, null, null);
        assertTrue(books.update(b.getId(), b, Set.of("title")).isEmpty());
    }

    @Test
    void updateKeepsCoverDataAndOtherFields() {
        Book b = book("Covered", BookFormat.PRINT, "Old", 1.0);
        b.setCoverData(new byte[] {1, 2, 3, (byte) 200, 0, 5});
        b.setRating(8);
        b.setReview("Great");
        b.setStartedAt("2024-01-02");
        b.setFinishedAt("2024-02-03");
        b.setReadStatus(ReadStatus.FINISHED);
        books.save(b);

        // The path SeriesService rename uses: findAll -> setSeries -> update.
        Book loaded = books.findAll().get(0);
        loaded.setSeries("New");
        loaded.setUpdatedAt(Instant.now());
        books.update(loaded.getId(), loaded, Set.of("series"));

        Book r = books.findById(b.getId()).orElseThrow();
        assertEquals("New", r.getSeries());
        assertArrayEquals(new byte[] {1, 2, 3, (byte) 200, 0, 5}, r.getCoverData());
        assertEquals(8, r.getRating());
        assertEquals("Great", r.getReview());
        assertEquals("2024-01-02", r.getStartedAt());
        assertEquals("2024-02-03", r.getFinishedAt());
        assertEquals(ReadStatus.FINISHED, r.getReadStatus());
        assertEquals(BookFormat.PRINT, r.getFormat());
        assertEquals(1.0, r.getSeriesNumber());
    }

    @Test
    void findAllReturnsSeriesFields() {
        books.save(book("A", BookFormat.AUDIOBOOK, "S", 1.0));
        books.save(book("B", BookFormat.EBOOK, "S", 2.5));
        List<Book> all = books.findAll();
        assertEquals(2, all.size());
        Book a = all.stream().filter(x -> x.getTitle().equals("A")).findFirst().orElseThrow();
        Book bb = all.stream().filter(x -> x.getTitle().equals("B")).findFirst().orElseThrow();
        assertEquals(BookFormat.AUDIOBOOK, a.getFormat());
        assertEquals(1.0, a.getSeriesNumber());
        assertEquals(BookFormat.EBOOK, bb.getFormat());
        assertEquals("S", bb.getSeries());
        assertEquals(2.5, bb.getSeriesNumber());
    }

    // ---- JdbcSeriesRepository ----

    @Test
    void upsertInsertsThenUpdatesByKey() {
        Series first = new Series("Cradle");
        first.setLatestReleased("Book 12");
        seriesRepo.upsert(first);
        assertNotNull(first.getUpdatedAt());

        Series second = new Series(" cradle ");
        second.setUpcoming("Book 13 in 2027");
        Series saved = seriesRepo.upsert(second);
        assertNotNull(saved.getUpdatedAt());

        List<Series> all = seriesRepo.findAll();
        assertEquals(1, all.size());
        Series s = all.get(0);
        assertEquals(" cradle ", s.getName());
        assertNull(s.getLatestReleased());
        assertEquals("Book 13 in 2027", s.getUpcoming());
        assertNotNull(s.getUpdatedAt());
        try (Connection c = db.getDataSource().getConnection();
             Statement st = c.createStatement();
             ResultSet rs = st.executeQuery("SELECT name_key FROM series")) {
            assertTrue(rs.next());
            assertEquals("cradle", rs.getString(1));
        } catch (Exception e) {
            fail(e);
        }
    }

    @Test
    void findByNameIsCaseAndWhitespaceInsensitive() {
        seriesRepo.upsert(new Series("Cradle"));
        assertTrue(seriesRepo.findByName("  CRADLE ").isPresent());
        assertEquals("Cradle", seriesRepo.findByName("cradle").orElseThrow().getName());
        assertTrue(seriesRepo.findByName("Other").isEmpty());
        assertTrue(seriesRepo.findByName(null).isEmpty());
    }

    @Test
    void nullableFieldsRoundTrip() {
        Series empty = new Series("Empty");
        seriesRepo.upsert(empty);
        Series e = seriesRepo.findByName("Empty").orElseThrow();
        assertNull(e.getCheckedAt());
        assertNull(e.getNotes());
        assertNull(e.getLatestReleased());
        assertNull(e.getUpcoming());

        Series full = new Series("Full");
        full.setCheckedAt(LocalDate.of(2026, 12, 14));
        full.setNotes("notes");
        full.setLatestReleased("L");
        full.setUpcoming("U");
        seriesRepo.upsert(full);
        Series f = seriesRepo.findByName("Full").orElseThrow();
        assertEquals(LocalDate.of(2026, 12, 14), f.getCheckedAt());
        assertEquals("notes", f.getNotes());
        assertEquals("L", f.getLatestReleased());
        assertEquals("U", f.getUpcoming());
    }

    @Test
    void deleteRemovesRow() {
        seriesRepo.upsert(new Series("Cradle"));
        assertTrue(seriesRepo.delete("Cradle"));
        assertFalse(seriesRepo.delete("Cradle"));
        assertTrue(seriesRepo.findAll().isEmpty());
    }

    @Test
    void specialCharactersInName() {
        String a = "Ascend Online [publication order] & 1/2 %";
        String b = "Ender's Game; DROP TABLE series;--";
        seriesRepo.upsert(new Series(a));
        seriesRepo.upsert(new Series(b));
        assertEquals(a, seriesRepo.findByName(a).orElseThrow().getName());
        assertEquals(b, seriesRepo.findByName(b).orElseThrow().getName());
        assertEquals(2, seriesRepo.findAll().size());
    }

    // ---- SeriesService end to end ----

    @Test
    void renameOnRealDatabaseMovesBooksAndStoredRow() {
        Book b1 = book("One", "Cradle", 1.0, ReadStatus.FINISHED);
        b1.setCoverData(new byte[] {9, 8, 7});
        b1.setRating(10);
        Book b2 = book("Two", "Cradle", 2.0, ReadStatus.READING);
        b2.setCoverData(new byte[] {6, 5, 4});
        books.save(b1);
        books.save(b2);
        Series row = new Series("Cradle");
        row.setNotes("keep me");
        seriesRepo.upsert(row);

        SeriesService service = new SeriesService(books, seriesRepo);
        service.update("Cradle", Map.of("name", "Cradle Saga"));

        Book r1 = books.findById(b1.getId()).orElseThrow();
        Book r2 = books.findById(b2.getId()).orElseThrow();
        assertEquals("Cradle Saga", r1.getSeries());
        assertEquals("Cradle Saga", r2.getSeries());
        assertArrayEquals(new byte[] {9, 8, 7}, r1.getCoverData());
        assertArrayEquals(new byte[] {6, 5, 4}, r2.getCoverData());
        assertEquals(10, r1.getRating());
        assertEquals("Cradle Saga", seriesRepo.findByName("cradle saga").orElseThrow().getName());
        assertEquals("keep me", seriesRepo.findByName("cradle saga").orElseThrow().getNotes());
        assertTrue(seriesRepo.findByName("cradle").isEmpty());
        assertEquals(1, seriesRepo.findAll().size());
    }

    @Test
    void overviewOnRealDatabase() {
        for (double n : new double[] {1, 2, 4}) {
            books.save(book("Book " + n, "Cradle", n, ReadStatus.FINISHED));
        }
        List<SeriesOverview> overview = new SeriesService(books, seriesRepo).overview(false);
        assertEquals(1, overview.size());
        assertEquals("Books 1–2, 4 finished · 3 missing", overview.get(0).statusText);
    }
}
