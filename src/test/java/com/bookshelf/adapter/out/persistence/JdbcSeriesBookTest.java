package com.bookshelf.adapter.out.persistence;

import static org.junit.jupiter.api.Assertions.*;

import com.bookshelf.domain.model.SeriesBook;
import java.sql.Connection;
import java.sql.Statement;
import java.util.List;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@Testcontainers(disabledWithoutDocker = true)
class JdbcSeriesBookTest {

    @Container
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

    static DatabaseConfig db;
    static JdbcSeriesBookRepository repo;

    @BeforeAll
    static void setUp() {
        db = new DatabaseConfig(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
        db.runMigrations();
        repo = new JdbcSeriesBookRepository(db.getDataSource());
    }

    @AfterAll
    static void tearDown() {
        if (db != null) db.close();
    }

    @BeforeEach
    void clean() throws Exception {
        try (Connection c = db.getDataSource().getConnection(); Statement s = c.createStatement()) {
            s.execute("TRUNCATE series_book");
        }
    }

    private SeriesBook book(String series, double number, String title) {
        SeriesBook b = new SeriesBook();
        b.setSeriesName(series);
        b.setNumber(number);
        b.setTitle(title);
        return b;
    }

    @Test
    void saveAssignsIdAndFindsBySeriesCaseInsensitively() {
        SeriesBook saved = repo.save(book("Cradle", 10, "Waybound"));
        assertNotNull(saved.getId());
        assertNotNull(saved.getCreatedAt());
        List<SeriesBook> found = repo.findBySeries(" cradle ");
        assertEquals(1, found.size());
        assertEquals(10.0, found.get(0).getNumber());
    }

    @Test
    void uniquePerSeriesAndNumber() {
        repo.save(book("Cradle", 1, "Unsouled"));
        assertThrows(RuntimeException.class, () -> repo.save(book("CRADLE", 1, "Dup")));
    }

    @Test
    void decimalNumberRoundTrips() {
        SeriesBook saved = repo.save(book("Cradle", 2.5, "Interlude"));
        assertEquals(2.5, repo.findById(saved.getId()).orElseThrow().getNumber());
        assertTrue(repo.findBySeriesAndNumber("cradle", 2.5).isPresent());
    }

    @Test
    void coverIsStoredSeparately() {
        SeriesBook saved = repo.save(book("Cradle", 1, "Unsouled"));
        byte[] bytes = {1, 2, 3};
        repo.saveCover(saved.getId(), bytes);
        assertArrayEquals(bytes, repo.findCover(saved.getId()).orElseThrow());
        assertTrue(repo.findById(saved.getId()).orElseThrow().isHasCover());
        repo.saveCover(saved.getId(), null);
        assertTrue(repo.findCover(saved.getId()).isEmpty());
        assertFalse(repo.findById(saved.getId()).orElseThrow().isHasCover());
    }

    @Test
    void renameSeriesMovesRowsAndTargetWinsOnClash() {
        repo.save(book("A", 1, "A1"));
        repo.save(book("A", 2, "A2"));
        repo.save(book("B", 2, "B2"));
        repo.renameSeries("A", "B");
        List<SeriesBook> b = repo.findBySeries("B");
        assertEquals(2, b.size());
        assertEquals("B", b.get(0).getSeriesName());
        assertEquals(1.0, b.get(0).getNumber());
        assertEquals("B2", b.get(1).getTitle());
        assertTrue(repo.findBySeries("A").isEmpty());
    }

    @Test
    void saveUpdatesExistingRow() {
        SeriesBook saved = repo.save(book("Cradle", 1, "Old"));
        saved.setTitle("New");
        repo.save(saved);
        assertEquals("New", repo.findById(saved.getId()).orElseThrow().getTitle());
        assertEquals(1, repo.findAll().size());
    }

    @Test
    void migrationIsRerunnable() {
        assertDoesNotThrow(() -> db.runMigrations());
    }
}
