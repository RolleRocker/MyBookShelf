package com.bookshelf.adapter.in.http;

import com.bookshelf.domain.exception.BookValidationException;
import com.bookshelf.domain.model.Book;
import com.bookshelf.domain.model.BookFormat;
import com.bookshelf.domain.model.ReadStatus;
import com.bookshelf.domain.model.Shelf;
import com.bookshelf.domain.port.out.BookRepository;
import com.bookshelf.domain.port.out.ShelfRepository;
import com.bookshelf.domain.service.BookService;
import com.bookshelf.framework.http.HttpRequest;
import com.bookshelf.framework.http.HttpResponse;
import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;

public class BookController {

    private static final org.slf4j.Logger logger = org.slf4j.LoggerFactory.getLogger(BookController.class);

    private static final int DEFAULT_PAGE_SIZE = 20;
    private static final int MAX_PAGE_SIZE = 100;

    private final BookRepository repository;
    private final BookService bookService;
    private final ShelfRepository shelfRepository;
    private final Gson gson;

    /** @param shelfRepository nullable; when set, deleted books are removed from shelves */
    public BookController(
        BookRepository repository,
        BookService bookService,
        ShelfRepository shelfRepository
    ) {
        this.repository = repository;
        this.bookService = java.util.Objects.requireNonNull(bookService);
        this.shelfRepository = shelfRepository;
        this.gson = GsonFactory.create();
    }

    public HttpResponse handleGetBooks(HttpRequest request) {
        try {
            String genre = request.getQueryParams().get("genre");
            String readStatusParam = request.getQueryParams().get("readStatus");
            String search = request.getQueryParams().get("search");
            String subject = request.getQueryParams().get("subject");

            ReadStatus readStatus = null;
            if (readStatusParam != null && !readStatusParam.isEmpty()) {
                try {
                    readStatus = ReadStatus.valueOf(readStatusParam);
                } catch (IllegalArgumentException e) {
                    return HttpResponse.badRequest("Invalid readStatus value");
                }
            }

            BookFormat formatFilter = null;
            String formatParam = request.getQueryParams().get("format");
            if (formatParam != null && !formatParam.isBlank()) {
                try {
                    formatFilter = parseFormatValue(formatParam.trim());
                } catch (IllegalArgumentException e) {
                    return HttpResponse.badRequest(e.getMessage());
                }
            }
            String seriesParam = request.getQueryParams().get("series");
            String seriesFilter = seriesParam != null && !seriesParam.isBlank() ? seriesParam.trim() : null;

            List<Book> books;
            if (search != null && !search.isBlank()) {
                books = repository.findBySearch(search.trim());
            } else if (subject != null && !subject.isBlank()) {
                books = repository.findBySubject(subject.trim());
            } else if (genre != null && !genre.isBlank()) {
                books = repository.findByGenre(genre);
            } else if (readStatus != null) {
                books = repository.findByReadStatus(readStatus);
            } else {
                books = repository.findAll();
            }

            // Apply readStatus filter on top of search, subject, or genre result
            if (
                readStatus != null &&
                ((search != null && !search.isBlank()) ||
                    (subject != null && !subject.isBlank()) ||
                    (genre != null && !genre.isBlank()))
            ) {
                ReadStatus finalReadStatus = readStatus;
                books = books
                    .stream()
                    .filter(b -> b.getReadStatus() == finalReadStatus)
                    .toList();
            }

            if (formatFilter != null) {
                BookFormat wanted = formatFilter;
                books = books.stream().filter(b -> b.getFormat() == wanted).toList();
            }
            if (seriesFilter != null) {
                books = books
                    .stream()
                    .filter(b -> b.getSeries() != null && b.getSeries().trim().equalsIgnoreCase(seriesFilter))
                    .toList();
            }

            String sortParam = request.getQueryParams().get("sort"); // e.g. "title,asc"
            if (sortParam != null && !sortParam.isBlank()) {
                String[] parts = sortParam.split(",", 2);
                String field = parts[0].trim();
                boolean desc =
                    parts.length > 1 &&
                    "desc".equalsIgnoreCase(parts[1].trim());

                if (field.equals("series")) {
                    // Unseried books stay last in both directions
                    Comparator<Book> bySeries = Comparator.comparing(
                        (Book b) -> b.getSeries() != null ? b.getSeries().toLowerCase(java.util.Locale.ROOT) : null,
                        Comparator.nullsLast(Comparator.<String>naturalOrder())
                    ).thenComparing(Book::getSeriesNumber, Comparator.nullsLast(Comparator.<Double>naturalOrder()))
                     .thenComparing(b -> b.getTitle() != null ? b.getTitle().toLowerCase() : "");
                    Comparator<Book> seriesOrder = desc
                        ? Comparator.comparing(
                            (Book b) -> b.getSeries() != null ? b.getSeries().toLowerCase(java.util.Locale.ROOT) : null,
                            Comparator.nullsLast(Comparator.<String>reverseOrder())
                        ).thenComparing(Book::getSeriesNumber, Comparator.nullsLast(Comparator.<Double>reverseOrder()))
                         .thenComparing(b -> b.getTitle() != null ? b.getTitle().toLowerCase() : "")
                        : bySeries;
                    books = books.stream().sorted(seriesOrder).toList();
                    field = "";
                }

                if (field.equals("purchased")) {
                    // Books without a purchase date stay last in both directions
                    Comparator<String> dates = desc ? Comparator.<String>reverseOrder() : Comparator.<String>naturalOrder();
                    books = books.stream().sorted(Comparator.comparing(Book::getPurchasedAt, Comparator.nullsLast(dates))).toList();
                    field = "";
                }

                Comparator<Book> comparator = switch (field) {
                    case "title" -> Comparator.comparing(b ->
                        b.getTitle() != null ? b.getTitle().toLowerCase() : ""
                    );
                    case "author" -> Comparator.comparing(b ->
                        b.getAuthor() != null ? b.getAuthor().toLowerCase() : ""
                    );
                    case "rating" -> Comparator.comparing(b ->
                        b.getRating() != null ? b.getRating() : 0
                    );
                    case "created" -> Comparator.comparing(b ->
                        b.getCreatedAt() != null
                            ? b.getCreatedAt()
                            : Instant.EPOCH
                    );
                    default -> null;
                };

                if (comparator != null) {
                    if (desc) comparator = comparator.reversed();
                    books = books.stream().sorted(comparator).toList();
                }
            }

            // Pagination
            String pageParam = request.getQueryParams().get("page");
            String sizeParam = request.getQueryParams().get("size");

            if (pageParam != null) {
                int page;
                try {
                    page = Integer.parseInt(pageParam);
                } catch (NumberFormatException e) {
                    return HttpResponse.badRequest("invalid page parameter");
                }
                if (page < 1) {
                    return HttpResponse.badRequest("page must be >= 1");
                }

                int size = DEFAULT_PAGE_SIZE;
                if (sizeParam != null) {
                    try {
                        size = Integer.parseInt(sizeParam);
                    } catch (NumberFormatException e) {
                        return HttpResponse.badRequest("invalid size parameter");
                    }
                }
                if (size < 1) size = DEFAULT_PAGE_SIZE;
                if (size > MAX_PAGE_SIZE) size = MAX_PAGE_SIZE;

                int totalItems = books.size();
                int totalPages = (int) Math.ceil((double) totalItems / size);
                int offset = (page - 1) * size;
                int end = Math.min(offset + size, totalItems);
                List<Book> pageItems = offset < totalItems ? books.subList(offset, end) : List.of();

                JsonArray pageArray = new JsonArray();
                for (Book book : pageItems) {
                    pageArray.add(enrichBookJson(book));
                }

                JsonObject wrapper = new JsonObject();
                wrapper.add("books", pageArray);
                wrapper.addProperty("page", page);
                wrapper.addProperty("size", size);
                wrapper.addProperty("totalItems", totalItems);
                wrapper.addProperty("totalPages", totalPages);
                return HttpResponse.ok(wrapper.toString());
            }

            JsonArray booksArray = new JsonArray();
            for (Book book : books) {
                booksArray.add(enrichBookJson(book));
            }
            return HttpResponse.ok(booksArray.toString());
        } catch (RuntimeException e) {
            logger.error("Error in handleGetBooks", e);
            return HttpResponse.internalServerError("Internal server error");
        }
    }

    public HttpResponse handleGetBook(HttpRequest request) {
        try {
            UUID id = ControllerUtils.parseUuid(request.getPathParams().get("id"));
            if (id == null) return HttpResponse.notFound("Book not found");

            return repository
                .findById(id)
                .map(book -> HttpResponse.ok(enrichBookJson(book).toString()))
                .orElse(HttpResponse.notFound("Book not found"));
        } catch (RuntimeException e) {
            logger.error("Error in handleGetBook", e);
            return HttpResponse.internalServerError("Internal server error");
        }
    }

    public HttpResponse handleGetBookByIsbn(HttpRequest request) {
        try {
            String isbn = request.getPathParams().get("isbn");
            return repository
                .findByIsbn(isbn)
                .map(book -> HttpResponse.ok(enrichBookJson(book).toString()))
                .orElse(HttpResponse.notFound("Book not found"));
        } catch (RuntimeException e) {
            logger.error("Error in handleGetBookByIsbn", e);
            return HttpResponse.internalServerError("Internal server error");
        }
    }

    public HttpResponse handleCreateBook(HttpRequest request) {
        JsonObject json = ControllerUtils.parseJsonBody(request.getBody());
        if (json == null) return HttpResponse.badRequest("Invalid JSON");

        try {
            Book book = new Book();
            String isbn = getStringField(json, "isbn");
            book.setIsbn(isbn == null || isbn.isEmpty() ? null : isbn);
            book.setTitle(getStringField(json, "title"));
            book.setAuthor(getStringField(json, "author"));
            book.setReadStatus(parseReadStatus(json));
            book.setGenre(getStringField(json, "genre"));
            book.setPublisher(getStringField(json, "publisher"));
            book.setPublishDate(getStringField(json, "publishDate"));
            book.setRating(safeGetRating(json));
            book.setPageCount(safeGetInt(json, "pageCount"));
            book.setReadingProgress(safeGetInt(json, "readingProgress"));
            book.setSubjects(parseSubjects(json));
            book.setReview(getStringField(json, "review"));
            book.setStartedAt(getStringField(json, "startedAt"));
            book.setFinishedAt(getStringField(json, "finishedAt"));
            book.setPurchasedAt(getStringField(json, "purchasedAt"));
            // Downloaded in the background by enrichment, only from allowlisted image hosts
            book.setCoverUrl(getStringField(json, "coverUrl"));
            book.setFormat(parseFormat(json));
            book.setSeries(getStringField(json, "series"));
            book.setSeriesNumber(safeGetDouble(json, "seriesNumber"));

            bookService.create(book);
            return HttpResponse.created(enrichBookJson(book).toString());
        } catch (BookValidationException | IllegalArgumentException e) {
            return HttpResponse.badRequest(e.getMessage());
        } catch (RuntimeException e) {
            logger.error("Error in handleCreateBook", e);
            return HttpResponse.internalServerError("Internal server error");
        }
    }

    public HttpResponse handleUpdateBook(HttpRequest request) {
        UUID id = ControllerUtils.parseUuid(request.getPathParams().get("id"));
        if (id == null) return HttpResponse.notFound("Book not found");

        var existing = repository.findById(id);
        if (existing.isEmpty()) {
            return HttpResponse.notFound("Book not found");
        }

        Book book = existing.get();

        JsonObject json = ControllerUtils.parseJsonBody(request.getBody());
        if (json == null) return HttpResponse.badRequest("Invalid JSON");

        if (json.has("readStatus") && json.get("readStatus").isJsonNull()) {
            return HttpResponse.badRequest("readStatus cannot be null");
        }

        try {
            // Parse everything before touching the book, so a bad field leaves it unchanged
            Integer rating = safeGetRating(json);
            Integer pageCount = safeGetInt(json, "pageCount");
            Integer readingProgress = safeGetInt(json, "readingProgress");
            ReadStatus readStatus = parseReadStatus(json);
            List<String> subjects = parseSubjects(json);
            BookFormat format = parseFormat(json);
            Double seriesNumber = safeGetDouble(json, "seriesNumber");

            String previousIsbn = book.getIsbn();
            String previousCoverUrl = book.getCoverUrl();

            // Partial update: only fields present in the JSON; explicit null clears
            if (json.has("title")) book.setTitle(getStringField(json, "title"));
            if (json.has("author")) book.setAuthor(getStringField(json, "author"));
            if (json.has("genre")) book.setGenre(getStringField(json, "genre"));
            if (json.has("isbn")) book.setIsbn(getStringField(json, "isbn"));
            if (json.has("publisher")) book.setPublisher(getStringField(json, "publisher"));
            if (json.has("publishDate")) book.setPublishDate(getStringField(json, "publishDate"));
            if (json.has("review")) book.setReview(getStringField(json, "review"));
            if (json.has("rating")) book.setRating(rating);
            if (json.has("pageCount")) book.setPageCount(pageCount);
            if (json.has("readingProgress")) book.setReadingProgress(readingProgress);
            if (json.has("subjects")) book.setSubjects(subjects);
            if (json.has("startedAt")) book.setStartedAt(getStringField(json, "startedAt"));
            if (json.has("finishedAt")) book.setFinishedAt(getStringField(json, "finishedAt"));
            if (json.has("purchasedAt")) book.setPurchasedAt(getStringField(json, "purchasedAt"));
            if (json.has("coverUrl")) book.setCoverUrl(getStringField(json, "coverUrl"));
            if (json.has("format")) book.setFormat(format);
            if (json.has("series")) book.setSeries(getStringField(json, "series"));
            if (json.has("seriesNumber")) book.setSeriesNumber(seriesNumber);
            if (readStatus != null) book.setReadStatus(readStatus);

            // The stored row, so fields changed concurrently by enrichment or another client show up
            Book stored = bookService.update(id, book, previousIsbn, previousCoverUrl, json.keySet())
                .orElse(null);
            if (stored == null) return HttpResponse.notFound("Book not found");

            return HttpResponse.ok(enrichBookJson(stored).toString());
        } catch (BookValidationException | IllegalArgumentException e) {
            return HttpResponse.badRequest(e.getMessage());
        } catch (RuntimeException e) {
            logger.error("Error in handleUpdateBook", e);
            return HttpResponse.internalServerError("Internal server error");
        }
    }

    public HttpResponse handleDeleteBook(HttpRequest request) {
        try {
            UUID id = ControllerUtils.parseUuid(request.getPathParams().get("id"));
            if (id == null) return HttpResponse.notFound("Book not found");

            if (repository.delete(id)) {
                if (shelfRepository != null) {
                    shelfRepository.removeBookFromAllShelves(id);
                }
                return HttpResponse.noContent();
            }
            return HttpResponse.notFound("Book not found");
        } catch (RuntimeException e) {
            logger.error("Error in handleDeleteBook", e);
            return HttpResponse.internalServerError("Internal server error");
        }
    }

    public HttpResponse handleReEnrich(HttpRequest request) {
        try {
            int queued = bookService.reEnrichAll();
            return HttpResponse.accepted("{\"queued\":" + queued + "}");
        } catch (IllegalStateException e) {
            return HttpResponse.internalServerError(e.getMessage());
        } catch (RuntimeException e) {
            logger.error("Error in handleReEnrich", e);
            return HttpResponse.internalServerError("Internal server error");
        }
    }

    public HttpResponse handleGetCover(HttpRequest request) {
        try {
            UUID id = ControllerUtils.parseUuid(request.getPathParams().get("id"));
            if (id == null) return HttpResponse.notFound("Book not found");

            return repository.findCover(id)
                .map(cover -> ControllerUtils.coverResponse(request, cover))
                .orElseGet(() -> HttpResponse.notFound("Cover not available"));
        } catch (RuntimeException e) {
            logger.error("Error in handleGetCover", e);
            return HttpResponse.internalServerError("Internal server error");
        }
    }

    private String getStringField(JsonObject json, String field) {
        return GsonFactory.getStringField(json, field);
    }

    private Integer safeGetInt(JsonObject json, String field) {
        if (!json.has(field) || json.get(field).isJsonNull()) return null;
        try {
            return json.get(field).getAsInt();
        } catch (NumberFormatException | UnsupportedOperationException e) {
            throw new IllegalArgumentException(
                "'" + field + "' must be a valid integer"
            );
        }
    }

    private Double safeGetDouble(JsonObject json, String field) {
        if (!json.has(field) || json.get(field).isJsonNull()) return null;
        try {
            return json.get(field).getAsNumber().doubleValue();
        } catch (NumberFormatException | UnsupportedOperationException | IllegalStateException e) {
            throw new IllegalArgumentException("'" + field + "' must be a number");
        }
    }

    /** Null if absent or JSON null. */
    private BookFormat parseFormat(JsonObject json) {
        if (!json.has("format") || json.get("format").isJsonNull()) return null;
        try {
            return parseFormatValue(json.get("format").getAsString());
        } catch (UnsupportedOperationException | IllegalStateException e) {
            throw new IllegalArgumentException(FORMAT_ERROR);
        }
    }

    private static final String FORMAT_ERROR = "format must be one of AUDIOBOOK, EBOOK, PRINT";

    private BookFormat parseFormatValue(String value) {
        try {
            return BookFormat.valueOf(value.trim().toUpperCase(java.util.Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException(FORMAT_ERROR);
        }
    }

    /** Parses a star rating (e.g. 3.5) into the internal 1-10 scale; null if absent. */
    private Integer safeGetRating(JsonObject json) {
        if (!json.has("rating") || json.get("rating").isJsonNull()) return null;
        double stars;
        try {
            stars = json.get("rating").getAsNumber().doubleValue();
        } catch (NumberFormatException | UnsupportedOperationException e) {
            throw new IllegalArgumentException(
                "Rating must be between 0.5 and 5 in 0.5 increments"
            );
        }
        return BookService.ratingFromStars(stars);
    }

    /** Null if absent or JSON null (callers reject an explicit null where it matters). */
    private ReadStatus parseReadStatus(JsonObject json) {
        if (!json.has("readStatus") || json.get("readStatus").isJsonNull()) return null;
        try {
            return ReadStatus.valueOf(json.get("readStatus").getAsString());
        } catch (IllegalArgumentException | UnsupportedOperationException | IllegalStateException e) {
            throw new IllegalArgumentException("Invalid readStatus");
        }
    }

    private List<String> parseSubjects(JsonObject json) {
        if (!json.has("subjects") || json.get("subjects").isJsonNull()) return null;
        if (!json.get("subjects").isJsonArray()) {
            throw new IllegalArgumentException("'subjects' must be an array of strings");
        }
        List<String> subjects = new ArrayList<>();
        try {
            for (var el : json.getAsJsonArray("subjects")) subjects.add(el.getAsString());
        } catch (UnsupportedOperationException | IllegalStateException e) {
            throw new IllegalArgumentException("'subjects' must be an array of strings");
        }
        return subjects;
    }

    private JsonObject enrichBookJson(Book book) {
        JsonObject obj = JsonParser.parseString(
            gson.toJson(book)
        ).getAsJsonObject();
        // Convert internal rating (0-10) to display rating (0-5, half-star increments)
        if (book.getRating() == null) {
            // Keep null as-is (Gson already serialized it as null)
        } else if (book.getRating() > 0) {
            int internal = book.getRating();
            if (internal % 2 == 0) {
                obj.addProperty("rating", internal / 2);
            } else {
                obj.addProperty("rating", internal / 2.0);
            }
        } else {
            obj.addProperty("rating", 0);
        }
        JsonArray shelvesArr = new JsonArray();
        if (shelfRepository != null) {
            List<Shelf> bookShelves = shelfRepository.findShelvesForBook(
                book.getId()
            );
            for (Shelf s : bookShelves) {
                JsonObject shelfObj = new JsonObject();
                shelfObj.addProperty("id", s.getId().toString());
                shelfObj.addProperty("name", s.getName());
                shelfObj.addProperty("color", s.getColor());
                shelvesArr.add(shelfObj);
            }
        }
        obj.add("shelves", shelvesArr);
        return obj;
    }
}
