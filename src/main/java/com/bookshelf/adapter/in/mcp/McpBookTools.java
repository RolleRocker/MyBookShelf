package com.bookshelf.adapter.in.mcp;

import com.bookshelf.domain.exception.BookValidationException;
import com.bookshelf.domain.model.Book;
import com.bookshelf.domain.model.BookFormat;
import com.bookshelf.domain.model.ReadStatus;
import com.bookshelf.domain.port.out.BookRepository;
import com.bookshelf.domain.service.BookService;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * The MCP tools that write books. All book rules are in {@link BookService}; this class parses
 * arguments and finds the book. When it is not certain which book is meant, nothing is changed and
 * the candidates are listed with their ids. Every problem comes back as tool text.
 */
class McpBookTools {

    private static final int MAX_CANDIDATES = 10;

    /** Tool argument -> Book property, for the fields both tools can set. */
    private static final Map<String, String> FIELDS = Map.of(
        "read_status", "readStatus",
        "rating", "rating",
        "progress", "readingProgress",
        "started_at", "startedAt",
        "finished_at", "finishedAt",
        "purchased_at", "purchasedAt",
        "review", "review",
        "format", "format",
        "series", "series",
        "series_number", "seriesNumber");

    private final BookRepository repository;
    private final BookService bookService;

    McpBookTools(BookRepository repository, BookService bookService) {
        this.repository = repository;
        this.bookService = bookService;
    }

    String addBook(JsonObject args) {
        if (bookService == null) return "Adding books is not available.";
        try {
            rejectUnknown(args, FIELDS.keySet(), Set.of("title", "author", "isbn", "allow_duplicate"));
            Book book = new Book();
            book.setTitle(text(args, "title"));
            book.setAuthor(text(args, "author"));
            book.setIsbn(isbn(args));
            applyFields(args, book);
            if (book.getReadStatus() == null) book.setReadStatus(ReadStatus.WANT_TO_READ);
            bookService.validate(book);

            if (!flag(args, "allow_duplicate")) {
                List<Book> same = repository.findAll().stream().filter(b -> isSameBook(b, book)).toList();
                if (!same.isEmpty()) {
                    return "Not added: this book is already on the shelf. Set allow_duplicate to true to add"
                        + " another copy.\n" + candidates(same);
                }
            }
            return "Added:\n" + McpToolHandler.formatBook(bookService.create(book));
        } catch (BookValidationException | IllegalArgumentException e) {
            return "Not added: " + e.getMessage();
        }
    }

    String updateBook(JsonObject args) {
        if (bookService == null) return "Updating books is not available.";
        try {
            rejectUnknown(args, FIELDS.keySet(), Set.of("id", "isbn", "title", "author"));
            Set<String> changed = new HashSet<>();
            FIELDS.forEach((arg, property) -> { if (args.has(arg)) changed.add(property); });
            if (changed.isEmpty()) return "Nothing changed: No fields to change were given.";
            if (args.has("read_status") && text(args, "read_status") == null) {
                return "Nothing changed: read_status cannot be cleared.";
            }
            applyFields(args, new Book()); // a bad value is reported before the book is looked up

            List<Book> matches = find(args);
            if (matches.size() != 1) return notOne(args, matches);

            UUID id = matches.get(0).getId();
            Book book = repository.findById(id).orElse(null);
            if (book == null) return "No book found.";
            applyFields(args, book);
            return bookService.update(id, book, book.getIsbn(), book.getCoverUrl(), changed)
                .map(stored -> "Updated:\n" + McpToolHandler.formatBook(stored))
                .orElse("No book found.");
        } catch (BookValidationException | IllegalArgumentException e) {
            return "Nothing changed: " + e.getMessage();
        }
    }

    // ---- finding the book ----

    /** The books that match the given id, ISBN or full title. */
    List<Book> find(JsonObject args) {
        String id = text(args, "id");
        String isbn = isbn(args);
        String title = text(args, "title");
        long given = Arrays.asList(id, isbn, title).stream().filter(v -> v != null).count();
        if (given != 1) {
            throw new IllegalArgumentException("give exactly one of id, isbn or title to say which book"
                + " (they only find the book and are not changed)");
        }
        String author = text(args, "author");
        return repository.findAll().stream().filter(b -> {
            if (id != null) return id.equalsIgnoreCase(b.getId().toString());
            if (isbn != null) return isbn.equals(b.getIsbn());
            return sameText(title, b.getTitle()) && authorContains(b, author);
        }).toList();
    }

    /** What to answer when the match is not exactly one book. */
    String notOne(JsonObject args, List<Book> matches) {
        if (!matches.isEmpty()) {
            return "Nothing changed: " + matches.size() + " books match. Use the id of the right one.\n"
                + candidates(matches);
        }
        String title = text(args, "title");
        List<Book> similar = title == null ? List.of() : repository.findBySearch(title);
        if (similar.isEmpty()) return "No book found.";
        return "Nothing changed: no book has exactly that title and author. Use the id if one of these is right.\n"
            + candidates(similar);
    }

    private static String candidates(List<Book> books) {
        StringBuilder sb = new StringBuilder();
        for (Book b : books.subList(0, Math.min(MAX_CANDIDATES, books.size()))) {
            sb.append("- ").append(McpToolHandler.formatBookOneLiner(b)).append(" (id ").append(b.getId()).append(")\n");
        }
        if (books.size() > MAX_CANDIDATES) {
            sb.append("... and ").append(books.size() - MAX_CANDIDATES).append(" more");
        }
        return sb.toString().trim();
    }

    private static boolean isSameBook(Book existing, Book added) {
        if (added.getIsbn() != null && added.getIsbn().equals(existing.getIsbn())) return true;
        return sameText(added.getTitle(), existing.getTitle()) && sameText(added.getAuthor(), existing.getAuthor());
    }

    private static boolean sameText(String a, String b) {
        return a != null && b != null && a.trim().equalsIgnoreCase(b.trim());
    }

    private static boolean authorContains(Book b, String author) {
        return author == null || (b.getAuthor() != null
            && b.getAuthor().toLowerCase(Locale.ROOT).contains(author.toLowerCase(Locale.ROOT)));
    }

    // ---- arguments ----

    /** A misspelled argument must not be silently ignored. */
    @SafeVarargs
    static void rejectUnknown(JsonObject args, Set<String>... allowed) {
        for (String key : args.keySet()) {
            if (Arrays.stream(allowed).noneMatch(names -> names.contains(key))) {
                throw new IllegalArgumentException("Unknown argument: " + key);
            }
        }
    }

    /** Sets the fields present in args; null or blank clears. */
    private static void applyFields(JsonObject args, Book book) {
        if (args.has("read_status")) book.setReadStatus(enumValue(args, "read_status", ReadStatus.class));
        if (args.has("rating")) {
            Double stars = number(args, "rating");
            book.setRating(stars == null ? null : Integer.valueOf(BookService.ratingFromStars(stars)));
        }
        if (args.has("progress")) {
            Double progress = number(args, "progress");
            if (progress != null && progress != Math.rint(progress)) {
                throw new IllegalArgumentException("progress must be a whole number");
            }
            book.setReadingProgress(progress == null ? null : Integer.valueOf(progress.intValue()));
        }
        if (args.has("started_at")) book.setStartedAt(text(args, "started_at"));
        if (args.has("finished_at")) book.setFinishedAt(text(args, "finished_at"));
        if (args.has("purchased_at")) book.setPurchasedAt(text(args, "purchased_at"));
        if (args.has("review")) book.setReview(text(args, "review"));
        if (args.has("format")) book.setFormat(enumValue(args, "format", BookFormat.class));
        if (args.has("series")) book.setSeries(text(args, "series"));
        if (args.has("series_number")) book.setSeriesNumber(number(args, "series_number"));
    }

    /** The trimmed text, or null if absent, null or blank. */
    static String text(JsonObject args, String key) {
        JsonElement value = args.get(key);
        if (value == null || value.isJsonNull()) return null;
        if (!value.isJsonPrimitive()) throw new IllegalArgumentException(key + " must be text");
        String text = value.getAsString().trim();
        return text.isEmpty() ? null : text;
    }

    private static String isbn(JsonObject args) {
        String isbn = text(args, "isbn");
        return isbn == null ? null : isbn.replaceAll("[\\s-]", "").toUpperCase(Locale.ROOT);
    }

    private static Double number(JsonObject args, String key) {
        String text = text(args, key);
        if (text == null) return null;
        try {
            return Double.valueOf(text);
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(key + " must be a number");
        }
    }

    private static boolean flag(JsonObject args, String key) {
        return "true".equalsIgnoreCase(text(args, key));
    }

    private static <E extends Enum<E>> E enumValue(JsonObject args, String key, Class<E> type) {
        String text = text(args, key);
        if (text == null) return null;
        try {
            return Enum.valueOf(type, text.toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException(key + " must be one of " + Arrays.toString(type.getEnumConstants()));
        }
    }

    // ---- definitions ----

    static JsonObject addBookSchema() {
        JsonObject props = new JsonObject();
        prop(props, "title", "string", "Book title (required unless isbn is given)");
        prop(props, "author", "string", "Author (required unless isbn is given)");
        prop(props, "isbn", "string", "ISBN, 10 or 13 digits. Enough on its own: details and cover are then fetched");
        fieldProps(props, "");
        prop(props, "allow_duplicate", "boolean", "Add it even if the same book is already on the shelf (default false)");
        return schema(props);
    }

    static JsonObject updateBookSchema() {
        JsonObject props = new JsonObject();
        prop(props, "id", "string", "Which book: its id. Give exactly one of id, isbn or title");
        prop(props, "isbn", "string", "Which book: its ISBN");
        prop(props, "title", "string", "Which book: its full title. The title itself is not changed");
        prop(props, "author", "string", "Narrows a title down to one author (optional)");
        fieldProps(props, " (null clears)");
        return schema(props);
    }

    private static void fieldProps(JsonObject props, String clears) {
        prop(props, "read_status", "string",
            "Read status. Fills in or clears the start and finish dates unless they are given", (Object[]) ReadStatus.values());
        prop(props, "rating", "number", "Stars, 0.5 to 5 in steps of 0.5" + clears);
        prop(props, "progress", "integer", "Reading progress in percent, 0 to 100" + clears);
        prop(props, "started_at", "string", "Date started, YYYY-MM-DD" + clears);
        prop(props, "finished_at", "string", "Date finished, YYYY-MM-DD" + clears);
        prop(props, "purchased_at", "string", "Date bought, YYYY-MM-DD" + clears);
        prop(props, "review", "string", "Review or personal notes" + clears);
        prop(props, "format", "string", "Format" + clears, (Object[]) BookFormat.values());
        prop(props, "series", "string", "Series name" + clears);
        prop(props, "series_number", "number", "Number in the series, e.g. 3 or 2.5" + clears);
    }

    static void prop(JsonObject props, String name, String type, String description, Object... allowed) {
        JsonObject prop = new JsonObject();
        prop.addProperty("type", type);
        prop.addProperty("description", description);
        if (allowed.length > 0) {
            JsonArray values = new JsonArray();
            for (Object value : allowed) values.add(value.toString());
            prop.add("enum", values);
        }
        props.add(name, prop);
    }

    static JsonObject schema(JsonObject props) {
        JsonObject schema = new JsonObject();
        schema.addProperty("type", "object");
        schema.add("properties", props);
        return schema;
    }
}
