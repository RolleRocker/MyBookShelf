package com.bookshelf.domain.service;

import static org.junit.jupiter.api.Assertions.*;

import com.bookshelf.adapter.out.persistence.InMemoryBookRepository;
import com.bookshelf.adapter.out.persistence.InMemoryGoalRepository;
import com.bookshelf.domain.exception.BookValidationException;
import com.bookshelf.domain.model.Book;
import com.bookshelf.domain.model.GoalProgress;
import com.bookshelf.domain.model.ReadStatus;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class GoalServiceTest {

    private final InMemoryBookRepository books = new InMemoryBookRepository();
    private final InMemoryGoalRepository goals = new InMemoryGoalRepository();
    // Day 100 of 365: a target of 73 books is exactly 20 books by today.
    private final GoalService service = new GoalService(goals, books,
            Clock.fixed(Instant.parse("2026-04-10T12:00:00Z"), ZoneOffset.UTC));

    private void finished(int count, String finishedAt, String createdAt) {
        for (int i = 0; i < count; i++) {
            Book b = new Book();
            b.setId(UUID.randomUUID());
            b.setTitle("T");
            b.setReadStatus(ReadStatus.FINISHED);
            b.setFinishedAt(finishedAt);
            b.setCreatedAt(Instant.parse(createdAt));
            books.save(b);
        }
    }

    private static void check(GoalProgress p, int progress, int percentage, boolean onPace, int delta) {
        assertEquals(progress, p.progress());
        assertEquals(percentage, p.percentage());
        assertEquals(onPace, p.onPace());
        assertEquals(delta, p.paceDelta());
    }

    @Test
    void currentYearIsMeasuredAgainstAnEvenPace() {
        finished(19, "2026-02-01", "2026-02-01T00:00:00Z");
        check(service.create(2026, 73), 19, 26, false, -1);
        finished(1, "2026-02-01", "2026-02-01T00:00:00Z");
        check(service.find(2026).orElseThrow(), 20, 27, true, 0);
        finished(3, "2026-02-01", "2026-02-01T00:00:00Z");
        check(service.find(2026).orElseThrow(), 23, 31, true, 3);
    }

    @Test
    void otherYearsAreMeasuredAgainstTheFullTarget() {
        finished(4, "2025-12-31", "2026-02-01T00:00:00Z");
        check(service.create(2025, 5), 4, 80, false, -1);
        check(service.update(2025, 2).orElseThrow(), 4, 100, true, 2);
        check(service.create(2027, 5), 0, 0, false, -5);
    }

    @Test
    void addedDateCountsWhenThereIsNoFinishDate() {
        finished(1, null, "2025-12-31T23:59:59Z");
        finished(1, null, "2026-01-01T00:00:00Z");
        assertEquals(1, service.create(2025, 5).progress());
        assertEquals(1, service.create(2026, 5).progress());
        assertEquals(2, service.list().size());
    }

    @Test
    void outOfRangeValuesStoreNothing() {
        assertThrows(BookValidationException.class, () -> service.create(1999, 5));
        assertThrows(BookValidationException.class, () -> service.create(2101, 5));
        assertThrows(BookValidationException.class, () -> service.create(2026, 0));
        assertThrows(BookValidationException.class, () -> service.update(2026, 0));
        assertTrue(goals.findAll().isEmpty());
        assertTrue(service.update(2026, 5).isEmpty());
    }
}
