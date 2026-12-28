package com.bookshelf.domain.service;

import com.bookshelf.domain.exception.BookValidationException;
import com.bookshelf.domain.exception.DuplicateShelfException;
import com.bookshelf.domain.model.Shelf;
import com.bookshelf.domain.port.out.ShelfRepository;

import java.time.Instant;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

/** The rules for a shelf's own fields and for which books are on it, shared by REST and MCP. */
public class ShelfService {

    private static final String DEFAULT_COLOR = "#C4975A";
    private static final int MAX_NAME_LENGTH = 100;
    private static final int MAX_DESCRIPTION_LENGTH = 2000;
    private static final int MAX_NOTES_LENGTH = 5000;
    private static final Set<String> VALID_SORT_FIELDS = Set.of("custom", "title", "author", "rating", "created", "purchased");
    private static final Set<String> VALID_SORT_DIRECTIONS = Set.of("asc", "desc");
    private static final Pattern HEX_COLOR_PATTERN = Pattern.compile("^#[0-9a-fA-F]{6}$");

    private final ShelfRepository shelfRepository;

    public ShelfService(ShelfRepository shelfRepository) {
        this.shelfRepository = shelfRepository;
    }

    /**
     * Stores a new shelf last in the list, with defaults for a missing color and sort order.
     *
     * @throws DuplicateShelfException the name is taken
     * @throws BookValidationException a field breaks a rule
     */
    public Shelf create(Shelf shelf) {
        validateName(shelf.getName(), null);
        validateOtherFields(shelf);

        shelf.setId(UUID.randomUUID());
        shelf.setName(shelf.getName().trim());
        if (shelf.getColor() == null) shelf.setColor(DEFAULT_COLOR);
        if (shelf.getSortField() == null) shelf.setSortField("custom");
        if (shelf.getSortDirection() == null) shelf.setSortDirection("asc");
        shelf.setPosition(shelfRepository.getMaxShelfPosition() + 1);
        Instant now = Instant.now();
        shelf.setCreatedAt(now);
        shelf.setUpdatedAt(now);
        return shelfRepository.save(shelf);
    }

    /**
     * Changes the named fields (property names) to the values in {@code changes}. Null clears
     * description and notes, and leaves color and sort order as they are. If any value breaks a
     * rule, nothing is changed.
     *
     * @return the stored shelf, or empty if there is no such shelf
     */
    public Optional<Shelf> update(UUID id, Shelf changes, Set<String> fields) {
        Shelf shelf = shelfRepository.findById(id).orElse(null);
        if (shelf == null) return Optional.empty();
        if (fields.contains("name")) validateName(changes.getName(), id);
        validateOtherFields(changes);

        if (fields.contains("name")) shelf.setName(changes.getName().trim());
        if (fields.contains("description")) shelf.setDescription(changes.getDescription());
        if (fields.contains("notes")) shelf.setNotes(changes.getNotes());
        if (changes.getColor() != null) shelf.setColor(changes.getColor());
        if (changes.getSortField() != null) shelf.setSortField(changes.getSortField());
        if (changes.getSortDirection() != null) shelf.setSortDirection(changes.getSortDirection());
        shelf.setUpdatedAt(Instant.now());
        return shelfRepository.update(id, shelf);
    }

    /** Puts an existing book last on an existing shelf. Returns false if it is already there. */
    public boolean addBook(UUID shelfId, UUID bookId) {
        if (shelfRepository.hasBook(shelfId, bookId)) return false;
        shelfRepository.addBook(shelfId, bookId);
        return true;
    }

    /** Takes a book off a shelf; the book itself stays. Returns false if it is not on the shelf. */
    public boolean removeBook(UUID shelfId, UUID bookId) {
        if (!shelfRepository.hasBook(shelfId, bookId)) return false;
        shelfRepository.removeBook(shelfId, bookId);
        return true;
    }

    private void validateName(String name, UUID ownId) {
        if (name == null || name.isBlank()) throw new BookValidationException("name is required");
        String trimmed = name.trim();
        if (trimmed.length() > MAX_NAME_LENGTH) {
            throw new BookValidationException("name must be " + MAX_NAME_LENGTH + " characters or fewer");
        }
        String lower = trimmed.toLowerCase(Locale.ROOT);
        boolean taken = shelfRepository.findAll().stream()
                .anyMatch(s -> s.getName().toLowerCase(Locale.ROOT).equals(lower) && !s.getId().equals(ownId));
        if (taken) throw new DuplicateShelfException("Shelf name already exists");
    }

    /** Null always passes: it means a default, a cleared text or no change. */
    private static void validateOtherFields(Shelf shelf) {
        if (shelf.getColor() != null && !HEX_COLOR_PATTERN.matcher(shelf.getColor()).matches()) {
            throw new BookValidationException("Invalid color format (must be #RRGGBB)");
        }
        if (shelf.getSortField() != null && !VALID_SORT_FIELDS.contains(shelf.getSortField())) {
            throw new BookValidationException("Invalid sortField");
        }
        if (shelf.getSortDirection() != null && !VALID_SORT_DIRECTIONS.contains(shelf.getSortDirection())) {
            throw new BookValidationException("Invalid sortDirection");
        }
        validateLength(shelf.getDescription(), "description", MAX_DESCRIPTION_LENGTH);
        validateLength(shelf.getNotes(), "notes", MAX_NOTES_LENGTH);
    }

    private static void validateLength(String value, String field, int max) {
        if (value != null && value.length() > max) {
            throw new BookValidationException(field + " exceeds maximum length of " + max);
        }
    }
}
