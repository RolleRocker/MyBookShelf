package com.bookshelf.adapter.in.http;

import com.bookshelf.domain.exception.BookValidationException;
import com.bookshelf.domain.exception.SeriesNotFoundException;
import com.bookshelf.domain.service.SeriesBookService;
import com.bookshelf.framework.http.HttpRequest;
import com.bookshelf.framework.http.HttpResponse;
import com.google.gson.Gson;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/** Purchase suggestions and the known books behind them. Series name is a query parameter (see SeriesController). */
public class SeriesBookController {

    private static final org.slf4j.Logger logger = org.slf4j.LoggerFactory.getLogger(SeriesBookController.class);

    private final SeriesBookService service;
    private final Gson gson = GsonFactory.create();

    public SeriesBookController(SeriesBookService service) {
        this.service = service;
    }

    public HttpResponse handleGetSuggestions(HttpRequest request) {
        try {
            return HttpResponse.ok(gson.toJson(service.suggestions(
                request.getQueryParams().get("status"), request.getQueryParams().get("series"))));
        } catch (IllegalArgumentException e) {
            return HttpResponse.badRequest(e.getMessage());
        } catch (RuntimeException e) {
            logger.error("Error in handleGetSuggestions", e);
            return HttpResponse.internalServerError("Internal server error");
        }
    }

    public HttpResponse handleListSeriesBooks(HttpRequest request) {
        String name = request.getQueryParams().get("name");
        if (name == null || name.isBlank()) return HttpResponse.badRequest("name is required");
        try {
            return HttpResponse.ok(gson.toJson(service.listForSeries(name)));
        } catch (SeriesNotFoundException e) {
            return HttpResponse.notFound("Series not found");
        } catch (RuntimeException e) {
            logger.error("Error in handleListSeriesBooks", e);
            return HttpResponse.internalServerError("Internal server error");
        }
    }

    public HttpResponse handlePutSeriesBook(HttpRequest request) {
        String name = request.getQueryParams().get("name");
        if (name == null || name.isBlank()) return HttpResponse.badRequest("name is required");
        JsonObject json = ControllerUtils.parseJsonBody(request.getBody());
        if (json == null) return HttpResponse.badRequest("Invalid JSON");

        // Numbers stay Number, explicit null stays null (clears the field).
        Map<String, Object> fields = new LinkedHashMap<>();
        for (Map.Entry<String, JsonElement> e : json.entrySet()) {
            JsonElement v = e.getValue();
            if (v.isJsonNull()) fields.put(e.getKey(), null);
            else if (v.isJsonPrimitive() && v.getAsJsonPrimitive().isString()) fields.put(e.getKey(), v.getAsString());
            else if (v.isJsonPrimitive() && v.getAsJsonPrimitive().isNumber()) fields.put(e.getKey(), v.getAsNumber());
            else if (v.isJsonPrimitive()) fields.put(e.getKey(), v.getAsBoolean());
            else fields.put(e.getKey(), v);
        }
        try {
            return HttpResponse.ok(gson.toJson(service.upsert(name, fields)));
        } catch (SeriesNotFoundException e) {
            return HttpResponse.notFound("Series not found");
        } catch (BookValidationException | IllegalArgumentException e) {
            return HttpResponse.badRequest(e.getMessage());
        } catch (RuntimeException e) {
            logger.error("Error in handlePutSeriesBook", e);
            return HttpResponse.internalServerError("Internal server error");
        }
    }

    public HttpResponse handleDeleteSeriesBook(HttpRequest request) {
        try {
            UUID id = ControllerUtils.parseUuid(request.getPathParams().get("id"));
            if (id == null || !service.delete(id)) return HttpResponse.notFound("Book not found");
            return HttpResponse.noContent();
        } catch (RuntimeException e) {
            logger.error("Error in handleDeleteSeriesBook", e);
            return HttpResponse.internalServerError("Internal server error");
        }
    }

    public HttpResponse handleGetCover(HttpRequest request) {
        try {
            UUID id = ControllerUtils.parseUuid(request.getPathParams().get("id"));
            if (id == null) return HttpResponse.notFound("Cover not available");
            return service.cover(id)
                .map(data -> ControllerUtils.coverResponse(request, data))
                .orElse(HttpResponse.notFound("Cover not available"));
        } catch (RuntimeException e) {
            logger.error("Error in handleGetCover", e);
            return HttpResponse.internalServerError("Internal server error");
        }
    }
}
