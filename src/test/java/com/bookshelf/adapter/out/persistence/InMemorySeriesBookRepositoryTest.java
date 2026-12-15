package com.bookshelf.adapter.out.persistence;

import static org.junit.jupiter.api.Assertions.*;

import com.bookshelf.domain.model.SeriesBook;
import java.util.List;
import org.junit.jupiter.api.Test;

class InMemorySeriesBookRepositoryTest {

    private final InMemorySeriesBookRepository repo = new InMemorySeriesBookRepository();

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
    void decimalNumberRoundTrips() {
        SeriesBook saved = repo.save(book("Cradle", 2.5, "Interlude"));
        assertEquals(2.5, repo.findById(saved.getId()).orElseThrow().getNumber());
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
}
