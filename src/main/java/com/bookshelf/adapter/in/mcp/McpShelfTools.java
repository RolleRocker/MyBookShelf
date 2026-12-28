package com.bookshelf.adapter.in.mcp;

import com.bookshelf.domain.exception.BookValidationException;
import com.bookshelf.domain.model.Book;
import com.bookshelf.domain.model.Shelf;
import com.bookshelf.domain.port.out.ShelfRepository;
import com.bookshelf.domain.service.ShelfService;
import com.google.gson.JsonObject;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * The MCP tools for shelves. All shelf rules are in {@link ShelfService}; this class parses
 * arguments and finds the shelf (by id or full name) and the book (as {@code update_book} does).
 * Every problem comes back as tool text, and then nothing has been changed.
 */
class McpShelfTools {

    private static final Set<String> SHELF_FIELDS = Set.of("name", "description", "notes", "color");
    private static final Set<String> SHELF_AND_BOOK = Set.of("shelf", "id", "isbn", "title", "author");
    private static final String NOT_AVAILABLE = "Changing shelves is not available.";

    private final ShelfRepository repository;
    private final ShelfService shelfService;
    private final McpBookTools bookTools;

    McpShelfTools(ShelfRepository repository, ShelfService shelfService, McpBookTools bookTools) {
        this.repository = repository;
        this.shelfService = shelfService;
        this.bookTools = bookTools;
    }

    String listShelves(JsonObject args) {
        try {
            McpBookTools.rejectUnknown(args, Set.of("shelf"));
            if (McpBookTools.text(args, "shelf") != null) return formatWithBooks(findShelf(args));
        } catch (IllegalArgumentException e) {
            return e.getMessage();
        }
        List<Shelf> shelves = repository.findAll();
        if (shelves.isEmpty()) return "No shelves.";
        StringBuilder sb = new StringBuilder(shelves.size() + (shelves.size() == 1 ? " shelf:\n" : " shelves:\n"));
        for (Shelf s : shelves) {
            sb.append("- ").append(s.getName()).append(" (").append(bookCount(s)).append(")");
            if (hasText(s.getDescription())) sb.append(" — ").append(s.getDescription());
            sb.append("\n");
        }
        return sb.toString().trim();
    }

    String saveShelf(JsonObject args) {
        if (shelfService == null) return NOT_AVAILABLE;
        try {
            McpBookTools.rejectUnknown(args, Set.of("shelf", "name", "description", "notes", "color"));
            Shelf values = new Shelf();
            values.setName(McpBookTools.text(args, "name"));
            values.setDescription(McpBookTools.text(args, "description"));
            values.setNotes(McpBookTools.text(args, "notes"));
            values.setColor(McpBookTools.text(args, "color"));
            if (!args.has("shelf")) return "Created:\n" + format(shelfService.create(values));

            Set<String> changed = new HashSet<>(args.keySet());
            changed.retainAll(SHELF_FIELDS);
            if (changed.isEmpty()) return "Nothing changed: No fields to change were given.";
            if (args.has("color") && values.getColor() == null) return "Nothing changed: color cannot be cleared.";
            return shelfService.update(findShelf(args).getId(), values, changed)
                .map(stored -> "Updated:\n" + format(stored))
                .orElse("Nothing changed: the shelf no longer exists.");
        } catch (BookValidationException | IllegalArgumentException e) {
            return "Nothing changed: " + e.getMessage();
        }
    }

    String addToShelf(JsonObject args) {
        if (shelfService == null) return NOT_AVAILABLE;
        try {
            McpBookTools.rejectUnknown(args, SHELF_AND_BOOK);
            Shelf shelf = findShelf(args);
            List<Book> matches = bookTools.find(args);
            if (matches.size() != 1) return bookTools.notOne(args, matches);
            Book book = matches.get(0);
            return shelfService.addBook(shelf.getId(), book.getId())
                ? "Added to " + shelf.getName() + ": " + McpToolHandler.formatBookOneLiner(book)
                : "Nothing changed: that book is already on " + shelf.getName() + ".";
        } catch (IllegalArgumentException e) {
            return "Nothing changed: " + e.getMessage();
        }
    }

    String removeFromShelf(JsonObject args) {
        if (shelfService == null) return NOT_AVAILABLE;
        try {
            McpBookTools.rejectUnknown(args, SHELF_AND_BOOK);
            Shelf shelf = findShelf(args);
            List<Book> matches = bookTools.find(args);
            if (matches.isEmpty()) return bookTools.notOne(args, matches);
            // A copy or namesake that is not on this shelf can't be the one meant.
            Set<UUID> onShelf = shelf.getBooks().stream().map(Book::getId).collect(Collectors.toSet());
            List<Book> there = matches.stream().filter(b -> onShelf.contains(b.getId())).toList();
            if (there.size() > 1) return bookTools.notOne(args, there);
            if (there.isEmpty() || !shelfService.removeBook(shelf.getId(), there.get(0).getId())) {
                return "Nothing changed: that book is not on " + shelf.getName() + ".";
            }
            return "Taken off " + shelf.getName() + " (the book itself stays): "
                + McpToolHandler.formatBookOneLiner(there.get(0));
        } catch (IllegalArgumentException e) {
            return "Nothing changed: " + e.getMessage();
        }
    }

    // ---- finding and showing shelves ----

    /** The shelf with the given id or full name (ignoring case), with its books. */
    private Shelf findShelf(JsonObject args) {
        String wanted = McpBookTools.text(args, "shelf");
        if (wanted == null) throw new IllegalArgumentException("shelf is required (its name or id)");
        List<Shelf> all = repository.findAll();
        return all.stream()
            .filter(s -> wanted.equalsIgnoreCase(s.getName()) || wanted.equalsIgnoreCase(s.getId().toString()))
            .findFirst()
            .flatMap(s -> repository.findById(s.getId()))
            .orElseThrow(() -> new IllegalArgumentException("No shelf is called \"" + wanted + "\". "
                + (all.isEmpty() ? "There are no shelves." : "Shelves: "
                    + all.stream().map(Shelf::getName).collect(Collectors.joining(", ")))));
    }

    private static String format(Shelf s) {
        StringBuilder sb = new StringBuilder();
        sb.append("Shelf: ").append(s.getName()).append(" (").append(bookCount(s)).append(")\n");
        if (hasText(s.getDescription())) sb.append("Description: ").append(s.getDescription()).append("\n");
        if (hasText(s.getNotes())) sb.append("Notes: ").append(s.getNotes()).append("\n");
        sb.append("Color: ").append(s.getColor()).append("\n");
        return sb.append("ID: ").append(s.getId()).toString();
    }

    private static String formatWithBooks(Shelf s) {
        StringBuilder sb = new StringBuilder(format(s));
        int number = 1;
        for (Book b : s.getBooks()) {
            sb.append("\n").append(number++).append(". ").append(McpToolHandler.formatBookOneLiner(b));
        }
        return sb.toString();
    }

    private static String bookCount(Shelf s) {
        return s.getBookCount() + (s.getBookCount() == 1 ? " book" : " books");
    }

    private static boolean hasText(String value) {
        return value != null && !value.isBlank();
    }

    // ---- definitions ----

    static JsonObject listShelvesSchema() {
        JsonObject props = new JsonObject();
        McpBookTools.prop(props, "shelf", "string", "Show the books on this shelf: its full name or id (optional)");
        return McpBookTools.schema(props);
    }

    static JsonObject saveShelfSchema() {
        JsonObject props = new JsonObject();
        McpBookTools.prop(props, "shelf", "string",
            "The existing shelf to change: its full name or id. Leave out to create a new shelf");
        McpBookTools.prop(props, "name", "string", "Name of the new shelf, or a new name for the existing one");
        McpBookTools.prop(props, "description", "string", "Description (null clears)");
        McpBookTools.prop(props, "notes", "string", "Notes (null clears)");
        McpBookTools.prop(props, "color", "string", "Color as #RRGGBB");
        return McpBookTools.schema(props);
    }

    static JsonObject shelfAndBookSchema() {
        JsonObject props = new JsonObject();
        McpBookTools.prop(props, "shelf", "string", "The shelf: its full name or id");
        McpBookTools.prop(props, "id", "string", "Which book: its id. Give exactly one of id, isbn or title");
        McpBookTools.prop(props, "isbn", "string", "Which book: its ISBN");
        McpBookTools.prop(props, "title", "string", "Which book: its full title");
        McpBookTools.prop(props, "author", "string", "Narrows a title down to one author (optional)");
        JsonObject schema = McpBookTools.schema(props);
        com.google.gson.JsonArray required = new com.google.gson.JsonArray();
        required.add("shelf");
        schema.add("required", required);
        return schema;
    }
}
