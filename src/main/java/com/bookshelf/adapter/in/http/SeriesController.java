package com.bookshelf.adapter.in.http;

import com.bookshelf.domain.exception.BookValidationException;
import com.bookshelf.domain.exception.SeriesNotFoundException;
import com.bookshelf.domain.model.SeriesOverview;
import com.bookshelf.domain.service.SeriesService;
import com.bookshelf.framework.http.HttpRequest;
import com.bookshelf.framework.http.HttpResponse;
import com.google.gson.Gson;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * The series name travels as the {@code name} query parameter: the router does not decode path
 * segments, and real names contain {@code /}, {@code &}, {@code %}. The request parser decodes query values.
 */
public class SeriesController {

    private static final org.slf4j.Logger logger = org.slf4j.LoggerFactory.getLogger(SeriesController.class);

    private final SeriesService seriesService;
    private final Gson gson = GsonFactory.create();

    public SeriesController(SeriesService seriesService) {
        this.seriesService = seriesService;
    }

    public HttpResponse handleGetSeries(HttpRequest request) {
        try {
            String name = request.getQueryParams().get("name");
            if (name != null) {
                return seriesService.find(name)
                    .map(o -> HttpResponse.ok(gson.toJson(o)))
                    .orElse(HttpResponse.notFound("Series not found"));
            }
            boolean activeOnly = "active".equals(request.getQueryParams().get("status"));
            return HttpResponse.ok(gson.toJson(seriesService.overview(activeOnly)));
        } catch (RuntimeException e) {
            logger.error("Error in handleGetSeries", e);
            return HttpResponse.internalServerError("Internal server error");
        }
    }

    public HttpResponse handleUpdateSeries(HttpRequest request) {
        String name = request.getQueryParams().get("name");
        if (name == null || name.isBlank()) return HttpResponse.badRequest("name is required");
        JsonObject json = ControllerUtils.parseJsonBody(request.getBody());
        if (json == null) return HttpResponse.badRequest("Invalid JSON");

        // Explicit null is kept (it clears the field); an absent key leaves the field alone.
        Map<String, Object> fields = new LinkedHashMap<>();
        for (Map.Entry<String, JsonElement> e : json.entrySet()) {
            JsonElement v = e.getValue();
            if (v.isJsonNull()) fields.put(e.getKey(), null);
            else if (v.isJsonPrimitive() && v.getAsJsonPrimitive().isString()) fields.put(e.getKey(), v.getAsString());
            else if (v.isJsonPrimitive() && v.getAsJsonPrimitive().isNumber()) fields.put(e.getKey(), v.getAsNumber());
            else if (v.isJsonPrimitive()) fields.put(e.getKey(), v.getAsBoolean());
            else fields.put(e.getKey(), v); // object/array: the service rejects any non-string value
        }
        try {
            SeriesOverview updated = seriesService.update(name, fields);
            return HttpResponse.ok(gson.toJson(updated));
        } catch (SeriesNotFoundException e) {
            return HttpResponse.notFound("Series not found");
        } catch (BookValidationException | IllegalArgumentException e) {
            return HttpResponse.badRequest(e.getMessage());
        } catch (RuntimeException e) {
            logger.error("Error in handleUpdateSeries", e);
            return HttpResponse.internalServerError("Internal server error");
        }
    }
}
