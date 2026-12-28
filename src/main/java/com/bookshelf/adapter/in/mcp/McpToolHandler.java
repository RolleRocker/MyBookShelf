package com.bookshelf.adapter.in.mcp;

import com.bookshelf.domain.exception.BookValidationException;
import com.bookshelf.domain.exception.SeriesNotFoundException;
import com.bookshelf.domain.model.Book;
import com.bookshelf.domain.model.BookFormat;
import com.bookshelf.domain.model.SeriesOverview;
import com.bookshelf.domain.model.SeriesBookView;
import com.bookshelf.domain.model.SuggestionGroup;
import com.bookshelf.domain.service.SeriesBookService;
import com.bookshelf.domain.service.SeriesService;
import com.bookshelf.domain.model.ReadStatus;
import com.bookshelf.domain.model.Shelf;
import com.bookshelf.domain.port.out.BookRepository;
import com.bookshelf.domain.port.out.ShelfRepository;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Locale;
import java.util.Optional;

public class McpToolHandler {

    private final BookRepository bookRepository;
    private final ShelfRepository shelfRepository;
    private final SeriesService seriesService;
    private final SeriesBookService seriesBookService;

    public McpToolHandler(BookRepository bookRepository, ShelfRepository shelfRepository,
                          SeriesService seriesService, SeriesBookService seriesBookService) {
        this.seriesBookService = seriesBookService;
        this.bookRepository = bookRepository;
        this.shelfRepository = shelfRepository;
        this.seriesService = seriesService;
    }

    public String checkBook(JsonObject args) {
        // ISBN branch
        if (args.has("isbn") && !args.get("isbn").isJsonNull()) {
            String isbn = args.get("isbn").getAsString().trim();
            Optional<Book> book = bookRepository.findByIsbn(isbn);
            if (book.isPresent()) {
                return "Yes, this book is on your shelf:\n" + formatBook(book.get());
            }
            return "No book found with ISBN " + isbn + ".";
        }

        // Title search branch
        if (!args.has("title") || args.get("title").isJsonNull()) {
            return "Please provide a title or ISBN to check.";
        }
        String title = args.get("title").getAsString().trim();
        String author = args.has("author") && !args.get("author").isJsonNull()
                ? args.get("author").getAsString().trim().toLowerCase(Locale.ROOT)
                : null;

        List<Book> results = bookRepository.findBySearch(title);
        if (author != null) {
            results = results.stream()
                    .filter(b -> b.getAuthor() != null
                            && b.getAuthor().toLowerCase(Locale.ROOT).contains(author))
                    .toList();
        }

        if (results.isEmpty()) {
            String msg = "No book found matching title \"" + title + "\"";
            if (author != null) {
                msg += " by " + author;
            }
            return msg + ".";
        }
        if (results.size() == 1) {
            return "Yes, this book is on your shelf:\n" + formatBook(results.get(0));
        }
        StringBuilder sb = new StringBuilder("Found " + results.size() + " matching books:\n");
        for (int i = 0; i < results.size(); i++) {
            sb.append(i + 1).append(". ").append(formatBookOneLiner(results.get(i))).append("\n");
        }
        return sb.toString().trim();
    }

    public String searchBooks(JsonObject args) {
        if (!args.has("query") || args.get("query").isJsonNull()) {
            return "Please provide a search query.";
        }
        String query = args.get("query").getAsString().trim();
        List<Book> results = bookRepository.findBySearch(query);
        if (results.isEmpty()) {
            return "No books found matching \"" + query + "\".";
        }
        StringBuilder sb = new StringBuilder("Found " + results.size() + " book(s):\n");
        for (Book b : results) {
            sb.append("- ").append(formatBookOneLiner(b)).append("\n");
        }
        return sb.toString().trim();
    }

    public String listBooks(JsonObject args) {
        String readStatusStr = args.has("readStatus") && !args.get("readStatus").isJsonNull()
                ? args.get("readStatus").getAsString().trim()
                : null;
        String genre = args.has("genre") && !args.get("genre").isJsonNull()
                ? args.get("genre").getAsString().trim()
                : null;

        String formatStr = args.has("format") && !args.get("format").isJsonNull()
                && !args.get("format").getAsString().isBlank()
                ? args.get("format").getAsString().trim()
                : null;
        String series = args.has("series") && !args.get("series").isJsonNull()
                && !args.get("series").getAsString().isBlank()
                ? args.get("series").getAsString().trim()
                : null;
        BookFormat format = null;
        if (formatStr != null) {
            try {
                format = BookFormat.valueOf(formatStr.toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException e) {
                return "format must be one of AUDIOBOOK, EBOOK, PRINT";
            }
        }

        List<Book> books;
        if (readStatusStr != null) {
            try {
                ReadStatus status = ReadStatus.valueOf(readStatusStr.toUpperCase(Locale.ROOT));
                books = bookRepository.findByReadStatus(status);
            } catch (IllegalArgumentException e) {
                return "Invalid readStatus: \"" + readStatusStr
                        + "\". Valid values: WANT_TO_READ, READING, FINISHED, DNF.";
            }
        } else if (genre != null) {
            books = bookRepository.findByGenre(genre);
        } else {
            books = bookRepository.findAll();
        }

        // Post-filter by genre if both readStatus and genre provided
        if (readStatusStr != null && genre != null) {
            books = books.stream()
                    .filter(b -> b.getGenre() != null
                            && b.getGenre().equalsIgnoreCase(genre))
                    .toList();
        }

        if (format != null) {
            BookFormat wanted = format;
            books = books.stream().filter(b -> b.getFormat() == wanted).toList();
        }
        if (series != null) {
            books = books.stream()
                    .filter(b -> b.getSeries() != null && b.getSeries().trim().equalsIgnoreCase(series))
                    .toList();
        }

        if (books.isEmpty()) {
            StringBuilder msg = new StringBuilder("No books found");
            if (format != null) msg.append(" with format ").append(format.name());
            if (series != null) msg.append(" in series \"").append(series).append("\"");
            if (readStatusStr != null) msg.append(" with status ").append(readStatusStr);
            if (genre != null) msg.append(" in genre \"").append(genre).append("\"");
            return msg.append(".").toString();
        }

        StringBuilder sb = new StringBuilder(books.size() + " book(s):\n");
        for (int i = 0; i < books.size(); i++) {
            sb.append(i + 1).append(". ").append(formatBookOneLiner(books.get(i))).append("\n");
        }
        return sb.toString().trim();
    }

    public String getBookByIsbn(JsonObject args) {
        if (!args.has("isbn") || args.get("isbn").isJsonNull()) {
            return "Please provide an ISBN.";
        }
        String isbn = args.get("isbn").getAsString().trim();
        Optional<Book> book = bookRepository.findByIsbn(isbn);
        if (book.isPresent()) {
            return formatBook(book.get());
        }
        return "No book found with ISBN " + isbn + ".";
    }

    public String getBookshelfStats(JsonObject args) {
        List<Book> all = bookRepository.findAll();
        if (all.isEmpty()) {
            return "Your bookshelf is empty.";
        }

        int total = all.size();
        int wantToRead = 0, reading = 0, finished = 0, dnf = 0;
        int ratedCount = 0;
        double ratingSum = 0;

        for (Book b : all) {
            if (b.getReadStatus() != null) {
                switch (b.getReadStatus()) {
                    case WANT_TO_READ -> wantToRead++;
                    case READING -> reading++;
                    case FINISHED -> finished++;
                    case DNF -> dnf++;
                }
            }
            if (b.getRating() != null && b.getRating() > 0) {
                ratedCount++;
                ratingSum += b.getRating();
            }
        }

        StringBuilder sb = new StringBuilder();
        sb.append("Your bookshelf has ").append(total).append(" book(s):\n");
        sb.append("- Want to read: ").append(wantToRead).append("\n");
        sb.append("- Reading: ").append(reading).append("\n");
        sb.append("- Finished: ").append(finished).append("\n");
        sb.append("- DNF: ").append(dnf).append("\n");
        if (ratedCount > 0) {
            sb.append("- Average rating: ")
                    .append(String.format("%.1f", ratingSum / ratedCount / 2.0))
                    .append("/5 (").append(ratedCount).append(" rated)");
        } else {
            sb.append("- No books rated yet");
        }
        return sb.toString();
    }

    public String listSeries(JsonObject args) {
        if (seriesService == null) return "Series are not available.";
        boolean activeOnly = args.has("active_only") && !args.get("active_only").isJsonNull()
                && args.get("active_only").getAsBoolean();
        List<SeriesOverview> all = seriesService.overview(activeOnly);
        if (all.isEmpty()) {
            return activeOnly ? "No active series." : "No series found.";
        }
        StringBuilder sb = new StringBuilder(all.size() + " series:\n");
        for (SeriesOverview o : all) {
            sb.append("- ").append(formatSeriesLine(o)).append("\n");
        }
        return sb.toString().trim();
    }

    public String updateSeries(JsonObject args) {
        if (seriesService == null) return "Series are not available.";
        if (!args.has("name") || args.get("name").isJsonNull() || args.get("name").getAsString().isBlank()) {
            return "Please provide the series name.";
        }
        String name = args.get("name").getAsString();
        Map<String, Object> fields = new HashMap<>();
        copyField(args, fields, "latest_released", "latestReleased");
        copyField(args, fields, "upcoming", "upcoming");
        copyField(args, fields, "checked_at", "checkedAt");
        copyField(args, fields, "notes", "notes");
        try {
            return formatSeriesLine(seriesService.update(name, fields));
        } catch (SeriesNotFoundException e) {
            String m = e.getMessage();
            return m != null && m.toLowerCase(Locale.ROOT).contains("not found") ? m : "Series not found: " + name;
        } catch (BookValidationException e) {
            return e.getMessage();
        }
    }

    private static final String NO_SUGGESTIONS = "Purchase suggestions are not available.";
    private static final String NAME_AND_NUMBER = "Please provide the series name and book number.";

    public String listPurchaseSuggestions(JsonObject args) {
        if (seriesBookService == null) return NO_SUGGESTIONS;
        String status = optString(args, "status");
        String series = optString(args, "series");
        List<SuggestionGroup> groups;
        try {
            groups = seriesBookService.suggestions(status, series);
        } catch (IllegalArgumentException e) {
            return e.getMessage();
        }
        if (groups.isEmpty()) return "No purchase suggestions.";
        StringBuilder sb = new StringBuilder();
        for (SuggestionGroup g : groups) {
            if (sb.length() > 0) sb.append("\n");
            sb.append(g.series).append(" (").append(g.statusText).append(")\n");
            for (SeriesBookView v : g.books) {
                sb.append("  #").append(formatNumber(v.number)).append(' ').append(valueOrUnknown(v.title))
                        .append(" — ").append(v.upcoming ? "upcoming " : "out ").append(releaseText(v)).append("\n");
            }
        }
        return sb.toString().trim();
    }

    public String listSeriesBooks(JsonObject args) {
        if (seriesBookService == null) return NO_SUGGESTIONS;
        String series = optString(args, "series");
        if (series == null) return "Please provide the series name.";
        try {
            List<SeriesBookView> books = seriesBookService.listForSeries(series);
            if (books.isEmpty()) return "No known books for " + series + ".";
            StringBuilder sb = new StringBuilder();
            for (SeriesBookView v : books) sb.append(formatSeriesBook(v)).append("\n");
            return sb.toString().trim();
        } catch (SeriesNotFoundException e) {
            return notFoundText(e, series);
        }
    }

    public String upsertSeriesBook(JsonObject args) {
        if (seriesBookService == null) return NO_SUGGESTIONS;
        String series = optString(args, "series");
        Double number = optNumber(args, "number");
        if (series == null || number == null) return NAME_AND_NUMBER;
        Map<String, Object> fields = new HashMap<>();
        fields.put("number", number);
        copyField(args, fields, "title", "title");
        copyField(args, fields, "release_date", "releaseDate");
        copyField(args, fields, "release_note", "releaseNote");
        copyField(args, fields, "url", "url");
        copyField(args, fields, "cover_url", "coverUrl");
        try {
            return formatSeriesBook(seriesBookService.upsert(series, fields));
        } catch (SeriesNotFoundException e) {
            return notFoundText(e, series);
        } catch (BookValidationException e) {
            return e.getMessage();
        }
    }

    public String deleteSeriesBook(JsonObject args) {
        if (seriesBookService == null) return NO_SUGGESTIONS;
        String series = optString(args, "series");
        Double number = optNumber(args, "number");
        if (series == null || number == null) return NAME_AND_NUMBER;
        return seriesBookService.deleteByNumber(series, number)
                ? "Deleted #" + formatNumber(number) + " from " + series + "."
                : "Not found.";
    }

    private String optString(JsonObject args, String key) {
        if (!args.has(key) || args.get(key).isJsonNull()) return null;
        String v = args.get(key).getAsString().trim();
        return v.isEmpty() ? null : v;
    }

    private Double optNumber(JsonObject args, String key) {
        if (!args.has(key) || args.get(key).isJsonNull()) return null;
        try {
            return args.get(key).getAsDouble();
        } catch (RuntimeException e) {
            return null;
        }
    }

    private String notFoundText(SeriesNotFoundException e, String name) {
        String m = e.getMessage();
        return m != null && m.toLowerCase(Locale.ROOT).contains("not found") ? m : "Series not found: " + name;
    }

    private static String formatNumber(double n) {
        return n == Math.floor(n) ? String.valueOf((long) n) : String.valueOf(n);
    }

    private String releaseText(SeriesBookView v) {
        if (v.releaseDate != null) return v.releaseDate;
        return v.releaseNote != null ? v.releaseNote : "date unknown";
    }

    private String formatSeriesBook(SeriesBookView v) {
        String when = v.releaseDate != null ? v.releaseDate : (v.releaseNote != null ? v.releaseNote : "date unknown");
        return "#" + formatNumber(v.number) + " " + valueOrUnknown(v.title) + " — " + when + (v.owned ? " [owned]" : "");
    }

    private void copyField(JsonObject args, Map<String, Object> fields, String argKey, String fieldKey) {
        if (!args.has(argKey)) return;
        fields.put(fieldKey, args.get(argKey).isJsonNull() ? null : args.get(argKey).getAsString());
    }

    private String formatSeriesLine(SeriesOverview o) {
        return o.name + ": " + o.statusText
                + " | latest: " + (o.latestReleased != null ? o.latestReleased : "—")
                + " | upcoming: " + (o.upcoming != null ? o.upcoming : "—")
                + " (checked " + (o.checkedAt != null ? o.checkedAt : "never") + ")";
    }

    /**
     * Returns the JSON array of tool definitions for tools/list response.
     */
    public JsonArray getToolDefinitions() {
        JsonArray tools = new JsonArray();
        tools.add(toolDef("check_book",
                "Check if a specific book is on the shelf by title, author, or ISBN",
                checkBookSchema()));
        tools.add(toolDef("search_books",
                "Full-text search across book titles and authors",
                searchBooksSchema()));
        tools.add(toolDef("list_books",
                "List books with optional read-status, genre, format or series filter",
                listBooksSchema()));
        tools.add(toolDef("get_book_by_isbn",
                "Look up a book by its ISBN",
                getBookByIsbnSchema()));
        tools.add(toolDef("add_book",
                "Add a book by title and author, or by ISBN alone. A book already on the shelf is reported, not added twice",
                McpBookTools.addBookSchema()));
        tools.add(toolDef("update_book",
                "Change a book's read status, rating, progress, dates, review, format or series. Only given fields change. "
                        + "If several books match, nothing changes and they are listed with ids",
                McpBookTools.updateBookSchema()));
        tools.add(toolDef("list_shelves",
                "List the shelves (collections), or the notes and books of one shelf",
                McpShelfTools.listShelvesSchema()));
        tools.add(toolDef("save_shelf",
                "Create a shelf, or change the name, description, notes or color of the one given as shelf. "
                        + "Only given fields change",
                McpShelfTools.saveShelfSchema()));
        tools.add(toolDef("add_to_shelf",
                "Put one book from the library on a shelf. If several books match, nothing changes and they are listed with ids",
                McpShelfTools.shelfAndBookSchema()));
        tools.add(toolDef("remove_from_shelf",
                "Take one book off a shelf. The book itself stays in the library",
                McpShelfTools.shelfAndBookSchema()));
        tools.add(toolDef("list_goals",
                "List the yearly reading goals with books finished and whether you are on pace",
                emptySchema()));
        tools.add(toolDef("set_goal",
                "Set how many books to finish in a year. Replaces the target if the year already has a goal",
                McpGoalTools.setGoalSchema()));
        tools.add(toolDef("get_bookshelf_stats",
                "Get summary statistics: counts by read status and average rating",
                emptySchema()));
        tools.add(toolDef("list_series",
                "List book series with reading status, latest released and upcoming books",
                listSeriesSchema()));
        tools.add(toolDef("update_series",
                "Update a series' latest released / upcoming info. Only given fields change; null clears a field",
                updateSeriesSchema()));
        tools.add(toolDef("list_purchase_suggestions",
                "List known series books you do not own yet (out now or upcoming), grouped by series",
                suggestionsSchema()));
        tools.add(toolDef("list_series_books",
                "List all known books of a series, marking the ones you own",
                seriesOnlySchema()));
        tools.add(toolDef("upsert_series_book",
                "Add or update a known book of a series by number. Only given fields change; null clears a field",
                upsertSeriesBookSchema()));
        tools.add(toolDef("delete_series_book",
                "Delete a known book of a series by number",
                deleteSeriesBookSchema()));
        return tools;
    }

    // --- Formatting helpers ---

    static String formatBook(Book b) {
        StringBuilder sb = new StringBuilder();
        sb.append("Title: ").append(valueOrUnknown(b.getTitle())).append("\n");
        sb.append("Author: ").append(valueOrUnknown(b.getAuthor())).append("\n");
        sb.append("Status: ").append(b.getReadStatus() != null ? b.getReadStatus().name() : "unknown").append("\n");
        if (b.getRating() != null && b.getRating() > 0) {
            sb.append("Rating: ").append(displayRating(b.getRating())).append("/5\n");
        }
        if (b.getGenre() != null) sb.append("Genre: ").append(b.getGenre()).append("\n");
        if (b.getIsbn() != null) sb.append("ISBN: ").append(b.getIsbn()).append("\n");
        if (b.getPublisher() != null) sb.append("Publisher: ").append(b.getPublisher()).append("\n");
        if (b.getPublishDate() != null) sb.append("Published: ").append(b.getPublishDate()).append("\n");
        if (b.getPageCount() != null) sb.append("Pages: ").append(b.getPageCount()).append("\n");
        if (b.getReadingProgress() != null && b.getReadStatus() == ReadStatus.READING) {
            sb.append("Progress: ").append(b.getReadingProgress()).append("%\n");
        }
        if (b.getFormat() != null) sb.append("Format: ").append(b.getFormat().name()).append("\n");
        if (b.getSeries() != null) {
            sb.append("Series: ").append(b.getSeries());
            if (b.getSeriesNumber() != null) sb.append(" #").append(formatNumber(b.getSeriesNumber()));
            sb.append("\n");
        }
        if (b.getStartedAt() != null) sb.append("Started: ").append(b.getStartedAt()).append("\n");
        if (b.getFinishedAt() != null) sb.append("Finished: ").append(b.getFinishedAt()).append("\n");
        if (b.getPurchasedAt() != null) sb.append("Bought: ").append(b.getPurchasedAt()).append("\n");
        if (b.getReview() != null) sb.append("Review: ").append(b.getReview()).append("\n");
        sb.append("ID: ").append(b.getId()).append("\n");
        return sb.toString().trim();
    }

    static String formatBookOneLiner(Book b) {
        StringBuilder sb = new StringBuilder();
        sb.append(valueOrUnknown(b.getTitle()));
        if (b.getAuthor() != null) sb.append(" by ").append(b.getAuthor());
        sb.append(" — ").append(b.getReadStatus() != null ? b.getReadStatus().name() : "unknown");
        if (b.getRating() != null && b.getRating() > 0) {
            sb.append(", rated ").append(displayRating(b.getRating())).append("/5");
        }
        if (b.getReadingProgress() != null && b.getReadStatus() == ReadStatus.READING) {
            sb.append(" (").append(b.getReadingProgress()).append("% progress)");
        }
        if (b.getSeries() != null && !b.getSeries().isBlank()) {
            sb.append(" [").append(b.getSeries().trim());
            Double n = b.getSeriesNumber();
            if (n != null) {
                sb.append(" #").append(n == Math.floor(n) ? String.valueOf((long) (double) n) : String.valueOf(n));
            }
            sb.append("]");
        }
        return sb.toString();
    }

    private static String valueOrUnknown(String value) {
        return value != null ? value : "(unknown)";
    }

    /** Converts internal rating (0-10) to display string (e.g. "3.5" or "4"). */
    private static String displayRating(int internal) {
        if (internal % 2 == 0) {
            return String.valueOf(internal / 2);
        }
        return String.format("%.1f", internal / 2.0);
    }

    // --- JSON Schema helpers ---

    private JsonObject toolDef(String name, String description, JsonObject inputSchema) {
        JsonObject tool = new JsonObject();
        tool.addProperty("name", name);
        tool.addProperty("description", description);
        tool.add("inputSchema", inputSchema);
        return tool;
    }

    private JsonObject checkBookSchema() {
        JsonObject schema = new JsonObject();
        schema.addProperty("type", "object");
        JsonObject props = new JsonObject();
        props.add("title", stringProp("Book title to search for"));
        props.add("author", stringProp("Author name to filter by (optional)"));
        props.add("isbn", stringProp("ISBN to look up directly (optional)"));
        schema.add("properties", props);
        return schema;
    }

    private JsonObject searchBooksSchema() {
        JsonObject schema = new JsonObject();
        schema.addProperty("type", "object");
        JsonObject props = new JsonObject();
        props.add("query", stringProp("Search query (matches title and author)"));
        schema.add("properties", props);
        JsonArray required = new JsonArray();
        required.add("query");
        schema.add("required", required);
        return schema;
    }

    private JsonObject listBooksSchema() {
        JsonObject schema = new JsonObject();
        schema.addProperty("type", "object");
        JsonObject props = new JsonObject();
        JsonObject statusProp = stringProp("Filter by read status");
        JsonArray enumValues = new JsonArray();
        enumValues.add("WANT_TO_READ");
        enumValues.add("READING");
        enumValues.add("FINISHED");
        enumValues.add("DNF");
        statusProp.add("enum", enumValues);
        props.add("readStatus", statusProp);
        props.add("genre", stringProp("Filter by genre"));
        JsonObject formatProp = stringProp("Filter by format (case-insensitive)");
        JsonArray formats = new JsonArray();
        formats.add("AUDIOBOOK");
        formats.add("EBOOK");
        formats.add("PRINT");
        formatProp.add("enum", formats);
        props.add("format", formatProp);
        props.add("series", stringProp("Filter by series name (case-insensitive)"));
        schema.add("properties", props);
        return schema;
    }

    private JsonObject listSeriesSchema() {
        JsonObject schema = new JsonObject();
        schema.addProperty("type", "object");
        JsonObject props = new JsonObject();
        JsonObject active = new JsonObject();
        active.addProperty("type", "boolean");
        active.addProperty("description", "Only series with news or unread books (default false: all series)");
        props.add("active_only", active);
        schema.add("properties", props);
        return schema;
    }

    private JsonObject updateSeriesSchema() {
        JsonObject schema = new JsonObject();
        schema.addProperty("type", "object");
        JsonObject props = new JsonObject();
        props.add("name", stringProp("Series name"));
        props.add("latest_released", stringProp("Latest released book, free text (null clears)"));
        props.add("upcoming", stringProp("Upcoming book, free text (null clears)"));
        props.add("checked_at", stringProp("Date the release info was checked, YYYY-MM-DD (null clears)"));
        props.add("notes", stringProp("Notes about the series (null clears)"));
        schema.add("properties", props);
        JsonArray required = new JsonArray();
        required.add("name");
        schema.add("required", required);
        return schema;
    }

    private JsonObject numberProp(String description) {
        JsonObject prop = new JsonObject();
        prop.addProperty("type", "number");
        prop.addProperty("description", description);
        return prop;
    }

    private JsonObject suggestionsSchema() {
        JsonObject schema = new JsonObject();
        schema.addProperty("type", "object");
        JsonObject props = new JsonObject();
        JsonObject status = stringProp("Only books that are out or upcoming (optional)");
        JsonArray values = new JsonArray();
        values.add("out");
        values.add("upcoming");
        status.add("enum", values);
        props.add("status", status);
        props.add("series", stringProp("Only this series (optional)"));
        schema.add("properties", props);
        return schema;
    }

    private JsonObject seriesOnlySchema() {
        JsonObject schema = new JsonObject();
        schema.addProperty("type", "object");
        JsonObject props = new JsonObject();
        props.add("series", stringProp("Series name"));
        schema.add("properties", props);
        JsonArray required = new JsonArray();
        required.add("series");
        schema.add("required", required);
        return schema;
    }

    private JsonObject upsertSeriesBookSchema() {
        JsonObject schema = new JsonObject();
        schema.addProperty("type", "object");
        JsonObject props = new JsonObject();
        props.add("series", stringProp("Series name (must be a series on the shelf)"));
        props.add("number", numberProp("Book number in the series, e.g. 3 or 2.5"));
        props.add("title", stringProp("Book title (null clears)"));
        props.add("release_date", stringProp("Release date, YYYY-MM-DD (null clears)"));
        props.add("release_note", stringProp("Release note, free text, e.g. 'spring 2027' (null clears)"));
        props.add("url", stringProp("Link to the book, https only (null clears)"));
        props.add("cover_url", stringProp("Cover image URL, https only, from Audible (m.media-amazon.com), Open Library (covers.openlibrary.org), Google Books (books.google.com) or archive.org (null clears)"));
        schema.add("properties", props);
        JsonArray required = new JsonArray();
        required.add("series");
        required.add("number");
        schema.add("required", required);
        return schema;
    }

    private JsonObject deleteSeriesBookSchema() {
        JsonObject schema = new JsonObject();
        schema.addProperty("type", "object");
        JsonObject props = new JsonObject();
        props.add("series", stringProp("Series name"));
        props.add("number", numberProp("Book number in the series"));
        schema.add("properties", props);
        JsonArray required = new JsonArray();
        required.add("series");
        required.add("number");
        schema.add("required", required);
        return schema;
    }

    private JsonObject getBookByIsbnSchema() {
        JsonObject schema = new JsonObject();
        schema.addProperty("type", "object");
        JsonObject props = new JsonObject();
        props.add("isbn", stringProp("ISBN (10 or 13 digit)"));
        schema.add("properties", props);
        JsonArray required = new JsonArray();
        required.add("isbn");
        schema.add("required", required);
        return schema;
    }

    private JsonObject emptySchema() {
        JsonObject schema = new JsonObject();
        schema.addProperty("type", "object");
        schema.add("properties", new JsonObject());
        return schema;
    }

    private JsonObject stringProp(String description) {
        JsonObject prop = new JsonObject();
        prop.addProperty("type", "string");
        prop.addProperty("description", description);
        return prop;
    }
}
