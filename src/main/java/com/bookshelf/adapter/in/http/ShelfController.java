package com.bookshelf.adapter.in.http;

import com.bookshelf.domain.exception.BookValidationException;
import com.bookshelf.domain.exception.DuplicateShelfException;
import com.bookshelf.domain.model.Book;
import com.bookshelf.domain.model.Shelf;
import com.bookshelf.domain.port.out.BookRepository;
import com.bookshelf.domain.port.out.ShelfRepository;
import com.bookshelf.domain.service.ShelfService;
import com.bookshelf.framework.http.HttpRequest;
import com.bookshelf.framework.http.HttpResponse;
import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

public class ShelfController {

    private static final org.slf4j.Logger logger = org.slf4j.LoggerFactory.getLogger(ShelfController.class);

    private final ShelfRepository shelfRepository;
    private final BookRepository bookRepository;
    private final ShelfService shelfService;
    private final Gson gson;

    public ShelfController(ShelfRepository shelfRepository, BookRepository bookRepository) {
        this(shelfRepository, bookRepository, new ShelfService(shelfRepository));
    }

    public ShelfController(ShelfRepository shelfRepository, BookRepository bookRepository,
                           ShelfService shelfService) {
        this.shelfRepository = shelfRepository;
        this.bookRepository = bookRepository;
        this.shelfService = shelfService;
        this.gson = GsonFactory.create();
    }

    public HttpResponse handleGetShelves(HttpRequest request) {
        try {
            List<Shelf> shelves = shelfRepository.findAll();
            JsonArray arr = new JsonArray();
            for (Shelf shelf : shelves) {
                arr.add(shelfToListJson(shelf));
            }
            return HttpResponse.ok(arr.toString());
        } catch (RuntimeException e) {
            logger.error("Error in handleGetShelves", e);
            return HttpResponse.internalServerError("Internal server error");
        }
    }

    public HttpResponse handleCreateShelf(HttpRequest request) {
        JsonObject json = ControllerUtils.parseJsonBody(request.getBody());
        if (json == null) return HttpResponse.badRequest("Invalid JSON");

        try {
            return HttpResponse.created(shelfToListJson(shelfService.create(parseShelf(json))).toString());
        } catch (DuplicateShelfException e) {
            return HttpResponse.conflict(e.getMessage());
        } catch (BookValidationException e) {
            return HttpResponse.badRequest(e.getMessage());
        } catch (RuntimeException e) {
            logger.error("Error in handleCreateShelf", e);
            return HttpResponse.internalServerError("Internal server error");
        }
    }

    public HttpResponse handleGetShelf(HttpRequest request) {
        try {
            UUID id = ControllerUtils.parseUuid(request.getPathParams().get("id"));
            if (id == null) return HttpResponse.notFound("Shelf not found");

            return shelfRepository.findById(id)
                    .map(shelf -> HttpResponse.ok(shelfToDetailJson(shelf).toString()))
                    .orElse(HttpResponse.notFound("Shelf not found"));
        } catch (RuntimeException e) {
            logger.error("Error in handleGetShelf", e);
            return HttpResponse.internalServerError("Internal server error");
        }
    }

    public HttpResponse handleUpdateShelf(HttpRequest request) {
        UUID id = ControllerUtils.parseUuid(request.getPathParams().get("id"));
        if (id == null) return HttpResponse.notFound("Shelf not found");

        JsonObject json = ControllerUtils.parseJsonBody(request.getBody());
        if (json == null) {
            return shelfRepository.findById(id).isEmpty()
                    ? HttpResponse.notFound("Shelf not found")
                    : HttpResponse.badRequest("Invalid JSON");
        }

        try {
            return shelfService.update(id, parseShelf(json), json.keySet())
                    .map(s -> HttpResponse.ok(shelfToListJson(s).toString()))
                    .orElse(HttpResponse.notFound("Shelf not found"));
        } catch (DuplicateShelfException e) {
            return HttpResponse.conflict(e.getMessage());
        } catch (BookValidationException e) {
            return HttpResponse.badRequest(e.getMessage());
        } catch (RuntimeException e) {
            logger.error("Error in handleUpdateShelf", e);
            return HttpResponse.internalServerError("Internal server error");
        }
    }

    public HttpResponse handleDeleteShelf(HttpRequest request) {
        try {
            UUID id = ControllerUtils.parseUuid(request.getPathParams().get("id"));
            if (id == null) return HttpResponse.notFound("Shelf not found");

            if (shelfRepository.delete(id)) {
                shelfRepository.renumberShelfPositions();
                return HttpResponse.noContent();
            }
            return HttpResponse.notFound("Shelf not found");
        } catch (RuntimeException e) {
            logger.error("Error in handleDeleteShelf", e);
            return HttpResponse.internalServerError("Internal server error");
        }
    }

    public HttpResponse handleAddBook(HttpRequest request) {
        UUID shelfId = ControllerUtils.parseUuid(request.getPathParams().get("id"));
        if (shelfId == null) return HttpResponse.notFound("Shelf not found");

        if (shelfRepository.findById(shelfId).isEmpty()) {
            return HttpResponse.notFound("Shelf not found");
        }

        JsonObject json = ControllerUtils.parseJsonBody(request.getBody());
        if (json == null) return HttpResponse.badRequest("Invalid JSON");

        String bookIdStr = getStringField(json, "bookId");
        if (bookIdStr == null || bookIdStr.isBlank()) {
            return HttpResponse.badRequest("bookId is required");
        }

        UUID bookId;
        try {
            bookId = UUID.fromString(bookIdStr);
        } catch (IllegalArgumentException e) {
            return HttpResponse.badRequest("Invalid bookId format");
        }

        if (bookRepository.findById(bookId).isEmpty()) {
            return HttpResponse.notFound("Book not found");
        }

        try {
            if (!shelfService.addBook(shelfId, bookId)) {
                return HttpResponse.conflict("Book already on shelf");
            }
            int position = shelfRepository.getMaxBookPosition(shelfId);

            JsonObject response = new JsonObject();
            response.addProperty("shelfId", shelfId.toString());
            response.addProperty("bookId", bookId.toString());
            response.addProperty("position", position);
            response.addProperty("addedAt", Instant.now().toString());
            return HttpResponse.created(response.toString());
        } catch (RuntimeException e) {
            logger.error("Error in handleAddBook", e);
            return HttpResponse.internalServerError("Internal server error");
        }
    }

    public HttpResponse handleRemoveBook(HttpRequest request) {
        try {
            UUID shelfId = ControllerUtils.parseUuid(request.getPathParams().get("id"));
            if (shelfId == null) return HttpResponse.notFound("Shelf not found");

            UUID bookId = ControllerUtils.parseUuid(request.getPathParams().get("bookId"));
            if (bookId == null) return HttpResponse.notFound("Book not found");

            if (shelfRepository.findById(shelfId).isEmpty()) {
                return HttpResponse.notFound("Shelf not found");
            }

            if (!shelfService.removeBook(shelfId, bookId)) {
                return HttpResponse.notFound("Book not on shelf");
            }
            return HttpResponse.noContent();
        } catch (RuntimeException e) {
            logger.error("Error in handleRemoveBook", e);
            return HttpResponse.internalServerError("Internal server error");
        }
    }

    public HttpResponse handleReorderShelves(HttpRequest request) {
        JsonObject json = ControllerUtils.parseJsonBody(request.getBody());
        if (json == null) return HttpResponse.badRequest("Invalid JSON");

        if (!json.has("order") || !json.get("order").isJsonArray()) {
            return HttpResponse.badRequest("order array is required");
        }

        JsonArray orderArr = json.getAsJsonArray("order");
        if (orderArr.isEmpty()) {
            return HttpResponse.badRequest("order array must not be empty");
        }

        List<UUID> order = new ArrayList<>();
        try {
            for (JsonElement el : orderArr) {
                order.add(UUID.fromString(el.getAsString()));
            }
        } catch (IllegalArgumentException e) {
            return HttpResponse.badRequest("Invalid UUID in order array");
        }

        // Validate: order must contain exactly all current shelf IDs
        List<Shelf> allShelves = shelfRepository.findAll();
        List<UUID> existingIds = allShelves.stream().map(Shelf::getId).toList();

        if (order.size() != existingIds.size() || !order.containsAll(existingIds)) {
            return HttpResponse.badRequest("order must contain exactly all shelf IDs");
        }

        try {
            shelfRepository.reorderShelves(order);
            List<Shelf> reordered = shelfRepository.findAll();
            JsonArray arr = new JsonArray();
            for (Shelf s : reordered) {
                arr.add(shelfToListJson(s));
            }
            return HttpResponse.ok(arr.toString());
        } catch (RuntimeException e) {
            logger.error("Error in handleReorderShelves", e);
            return HttpResponse.internalServerError("Internal server error");
        }
    }

    public HttpResponse handleReorderBooks(HttpRequest request) {
        UUID shelfId = ControllerUtils.parseUuid(request.getPathParams().get("id"));
        if (shelfId == null) return HttpResponse.notFound("Shelf not found");

        var shelfOpt = shelfRepository.findById(shelfId);
        if (shelfOpt.isEmpty()) {
            return HttpResponse.notFound("Shelf not found");
        }

        JsonObject json = ControllerUtils.parseJsonBody(request.getBody());
        if (json == null) return HttpResponse.badRequest("Invalid JSON");

        if (!json.has("order") || !json.get("order").isJsonArray()) {
            return HttpResponse.badRequest("order array is required");
        }

        JsonArray orderArr = json.getAsJsonArray("order");
        if (orderArr.isEmpty()) {
            return HttpResponse.badRequest("order array must not be empty");
        }

        List<UUID> order = new ArrayList<>();
        try {
            for (JsonElement el : orderArr) {
                order.add(UUID.fromString(el.getAsString()));
            }
        } catch (IllegalArgumentException e) {
            return HttpResponse.badRequest("Invalid UUID in order array");
        }

        // Validate: order must match exactly the books on this shelf
        Shelf shelf = shelfOpt.get();
        List<UUID> currentBookIds = shelf.getBooks() != null
                ? shelf.getBooks().stream().map(Book::getId).toList()
                : List.of();

        if (order.size() != currentBookIds.size() || !order.containsAll(currentBookIds)) {
            return HttpResponse.badRequest("order must contain exactly all book IDs on this shelf");
        }

        try {
            shelfRepository.reorderBooks(shelfId, order);

            // Auto-switch to custom sort
            shelf.setSortField("custom");
            shelf.setUpdatedAt(Instant.now());
            shelfRepository.update(shelfId, shelf);

            // Return updated shelf
            var updated = shelfRepository.findById(shelfId);
            return updated
                    .map(s -> HttpResponse.ok(shelfToDetailJson(s).toString()))
                    .orElse(HttpResponse.notFound("Shelf not found"));
        } catch (RuntimeException e) {
            logger.error("Error in handleReorderBooks", e);
            return HttpResponse.internalServerError("Internal server error");
        }
    }

    // --- JSON serialization helpers ---

    private JsonObject shelfToListJson(Shelf shelf) {
        JsonObject obj = new JsonObject();
        obj.addProperty("id", shelf.getId().toString());
        obj.addProperty("name", shelf.getName());
        addNullableString(obj, "description", shelf.getDescription());
        obj.addProperty("color", shelf.getColor());
        obj.addProperty("sortField", shelf.getSortField());
        obj.addProperty("sortDirection", shelf.getSortDirection());
        obj.addProperty("position", shelf.getPosition());
        obj.addProperty("bookCount", shelf.getBookCount());

        JsonArray coverIds = new JsonArray();
        if (shelf.getCoverBookIds() != null) {
            for (UUID uid : shelf.getCoverBookIds()) {
                coverIds.add(uid.toString());
            }
        }
        obj.add("coverBookIds", coverIds);

        obj.addProperty("createdAt", shelf.getCreatedAt() != null ? shelf.getCreatedAt().toString() : null);
        return obj;
    }

    private JsonObject shelfToDetailJson(Shelf shelf) {
        JsonObject obj = shelfToListJson(shelf);
        addNullableString(obj, "notes", shelf.getNotes());
        obj.addProperty("updatedAt", shelf.getUpdatedAt() != null ? shelf.getUpdatedAt().toString() : null);

        // Books array
        JsonArray booksArr = new JsonArray();
        if (shelf.getBooks() != null) {
            for (Book book : shelf.getBooks()) {
                booksArr.add(JsonParser.parseString(gson.toJson(book)));
            }
        }
        obj.add("books", booksArr);

        // Stats
        if (shelf.getStats() != null) {
            obj.add("stats", JsonParser.parseString(gson.toJson(shelf.getStats())));
        }

        return obj;
    }

    private void addNullableString(JsonObject obj, String key, String value) {
        if (value != null) {
            obj.addProperty(key, value);
        } else {
            obj.add(key, com.google.gson.JsonNull.INSTANCE);
        }
    }

    private String getStringField(JsonObject json, String field) {
        return GsonFactory.getStringField(json, field);
    }

    /** The shelf fields in the body; absent and null are both null here. */
    private Shelf parseShelf(JsonObject json) {
        Shelf shelf = new Shelf();
        shelf.setName(getStringField(json, "name"));
        shelf.setDescription(getStringField(json, "description"));
        shelf.setNotes(getStringField(json, "notes"));
        shelf.setColor(getStringField(json, "color"));
        shelf.setSortField(getStringField(json, "sortField"));
        shelf.setSortDirection(getStringField(json, "sortDirection"));
        return shelf;
    }
}
