package com.bookshelf.domain.service;

import com.bookshelf.domain.exception.BookValidationException;
import com.bookshelf.domain.exception.DuplicateGoalException;
import com.bookshelf.domain.model.Book;
import com.bookshelf.domain.model.GoalProgress;
import com.bookshelf.domain.model.ReadStatus;
import com.bookshelf.domain.model.ReadingGoal;
import com.bookshelf.domain.port.out.BookRepository;
import com.bookshelf.domain.port.out.GoalRepository;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** The rules for reading goals and how progress is counted, shared by REST and MCP. */
public class GoalService {

    private static final int MIN_YEAR = 2000;
    private static final int MAX_YEAR = 2100;

    private final GoalRepository goalRepository;
    private final BookRepository bookRepository;
    private final Clock clock;

    public GoalService(GoalRepository goalRepository, BookRepository bookRepository, Clock clock) {
        this.goalRepository = goalRepository;
        this.bookRepository = bookRepository;
        this.clock = clock;
    }

    public List<GoalProgress> list() {
        List<ReadingGoal> goals = goalRepository.findAll();
        if (goals.isEmpty()) return List.of();
        List<Book> books = bookRepository.findAll();
        return goals.stream().map(goal -> progress(goal, books)).toList();
    }

    public Optional<GoalProgress> find(int year) {
        return goalRepository.findByYear(year).map(this::progress);
    }

    /**
     * @throws BookValidationException the year or target is out of range
     * @throws DuplicateGoalException the year already has a goal
     */
    public GoalProgress create(int year, int target) {
        if (year < MIN_YEAR || year > MAX_YEAR) {
            throw new BookValidationException("year must be between " + MIN_YEAR + " and " + MAX_YEAR);
        }
        validateTarget(target);
        ReadingGoal goal = new ReadingGoal();
        goal.setId(UUID.randomUUID());
        goal.setYear(year);
        goal.setTarget(target);
        Instant now = clock.instant();
        goal.setCreatedAt(now);
        goal.setUpdatedAt(now);
        return progress(goalRepository.save(goal));
    }

    /**
     * Changes the target of an existing goal; empty if the year has none.
     *
     * @throws BookValidationException the target is out of range
     */
    public Optional<GoalProgress> update(int year, int target) {
        validateTarget(target);
        return goalRepository.update(year, target).map(this::progress);
    }

    public int currentYear() {
        return LocalDate.now(clock).getYear();
    }

    private static void validateTarget(int target) {
        if (target < 1) throw new BookValidationException("target must be at least 1");
    }

    private GoalProgress progress(ReadingGoal goal) {
        return progress(goal, bookRepository.findAll());
    }

    private GoalProgress progress(ReadingGoal goal, List<Book> books) {
        int target = goal.getTarget();
        int finished = (int) books.stream().filter(b -> finishedIn(b, goal.getYear())).count();
        int percentage = (int) Math.min(100, finished * 100L / target);

        LocalDate today = LocalDate.now(clock);
        // Only the current year has a pace; other years are measured against the full target.
        double expected = goal.getYear() == today.getYear()
                ? (double) target * today.getDayOfYear() / today.lengthOfYear()
                : target;
        return new GoalProgress(goal, finished, percentage, finished >= expected, finished - (int) Math.ceil(expected));
    }

    /** By the finish date, or by when the book was added (UTC) if it has no usable finish date. */
    private static boolean finishedIn(Book book, int year) {
        if (book.getReadStatus() != ReadStatus.FINISHED) return false;
        String finishedAt = book.getFinishedAt();
        if (finishedAt != null) {
            try {
                return Integer.parseInt(finishedAt.substring(0, 4)) == year;
            } catch (NumberFormatException | StringIndexOutOfBoundsException e) {
                // fall through to createdAt
            }
        }
        Instant start = Instant.parse(year + "-01-01T00:00:00Z");
        Instant end = Instant.parse((year + 1) + "-01-01T00:00:00Z");
        return book.getCreatedAt() != null && !book.getCreatedAt().isBefore(start) && book.getCreatedAt().isBefore(end);
    }
}
