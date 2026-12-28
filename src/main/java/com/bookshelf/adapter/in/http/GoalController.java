package com.bookshelf.adapter.in.http;

import com.bookshelf.domain.exception.BookValidationException;
import com.bookshelf.domain.exception.DuplicateGoalException;
import com.bookshelf.domain.model.GoalProgress;
import com.bookshelf.domain.port.out.BookRepository;
import com.bookshelf.domain.port.out.GoalRepository;
import com.bookshelf.domain.service.GoalService;
import com.bookshelf.framework.http.HttpRequest;
import com.bookshelf.framework.http.HttpResponse;
import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.time.Clock;

public class GoalController {

    private static final org.slf4j.Logger logger = org.slf4j.LoggerFactory.getLogger(GoalController.class);

    private final GoalRepository goalRepository;
    private final GoalService goalService;
    private final Gson gson;

    public GoalController(GoalRepository goalRepository, BookRepository bookRepository) {
        this(goalRepository, new GoalService(goalRepository, bookRepository, Clock.systemDefaultZone()));
    }

    public GoalController(GoalRepository goalRepository, GoalService goalService) {
        this.goalRepository = goalRepository;
        this.goalService = goalService;
        this.gson = GsonFactory.create();
    }

    public HttpResponse handleGetGoals(HttpRequest request) {
        try {
            JsonArray arr = new JsonArray();
            for (GoalProgress goal : goalService.list()) {
                arr.add(toJson(goal));
            }
            return HttpResponse.ok(arr.toString());
        } catch (RuntimeException e) {
            logger.error("Error in handleGetGoals", e);
            return HttpResponse.internalServerError("Internal server error");
        }
    }

    public HttpResponse handleGetGoal(HttpRequest request) {
        try {
            int year;
            try {
                year = Integer.parseInt(request.getPathParams().get("year"));
            } catch (NumberFormatException e) {
                return HttpResponse.notFound("Goal not found");
            }
            return goalService.find(year)
                .map(goal -> HttpResponse.ok(toJson(goal).toString()))
                .orElse(HttpResponse.notFound("Goal not found"));
        } catch (RuntimeException e) {
            logger.error("Error in handleGetGoal", e);
            return HttpResponse.internalServerError("Internal server error");
        }
    }

    public HttpResponse handleCreateGoal(HttpRequest request) {
        JsonObject json = ControllerUtils.parseJsonBody(request.getBody());
        if (json == null) return HttpResponse.badRequest("Invalid JSON");

        if (!json.has("year") || json.get("year").isJsonNull()) {
            return HttpResponse.badRequest("year is required");
        }
        if (!json.has("target") || json.get("target").isJsonNull()) {
            return HttpResponse.badRequest("target is required");
        }

        int year, target;
        try {
            year = json.get("year").getAsInt();
        } catch (NumberFormatException | UnsupportedOperationException e) {
            return HttpResponse.badRequest("year must be a valid integer");
        }
        try {
            target = json.get("target").getAsInt();
        } catch (NumberFormatException | UnsupportedOperationException e) {
            return HttpResponse.badRequest("target must be a valid integer");
        }

        try {
            return HttpResponse.created(toJson(goalService.create(year, target)).toString());
        } catch (BookValidationException e) {
            return HttpResponse.badRequest(e.getMessage());
        } catch (DuplicateGoalException e) {
            return HttpResponse.conflict("Goal for year " + year + " already exists");
        } catch (RuntimeException e) {
            logger.error("Error in handleCreateGoal", e);
            return HttpResponse.internalServerError("Internal server error");
        }
    }

    public HttpResponse handleUpdateGoal(HttpRequest request) {
        int year;
        try {
            year = Integer.parseInt(request.getPathParams().get("year"));
        } catch (NumberFormatException e) {
            return HttpResponse.notFound("Goal not found");
        }

        JsonObject json = ControllerUtils.parseJsonBody(request.getBody());
        if (json == null) return HttpResponse.badRequest("Invalid JSON");

        if (!json.has("target") || json.get("target").isJsonNull()) {
            return HttpResponse.badRequest("target is required");
        }

        int target;
        try {
            target = json.get("target").getAsInt();
        } catch (NumberFormatException | UnsupportedOperationException e) {
            return HttpResponse.badRequest("target must be a valid integer");
        }

        try {
            return goalService.update(year, target)
                .map(goal -> HttpResponse.ok(toJson(goal).toString()))
                .orElse(HttpResponse.notFound("Goal not found"));
        } catch (BookValidationException e) {
            return HttpResponse.badRequest(e.getMessage());
        } catch (RuntimeException e) {
            logger.error("Error in handleUpdateGoal", e);
            return HttpResponse.internalServerError("Internal server error");
        }
    }

    public HttpResponse handleDeleteGoal(HttpRequest request) {
        try {
            int year;
            try {
                year = Integer.parseInt(request.getPathParams().get("year"));
            } catch (NumberFormatException e) {
                return HttpResponse.notFound("Goal not found");
            }
            if (goalRepository.delete(year)) {
                return HttpResponse.noContent();
            }
            return HttpResponse.notFound("Goal not found");
        } catch (RuntimeException e) {
            logger.error("Error in handleDeleteGoal", e);
            return HttpResponse.internalServerError("Internal server error");
        }
    }

    private JsonObject toJson(GoalProgress p) {
        JsonObject obj = JsonParser.parseString(gson.toJson(p.goal())).getAsJsonObject();
        obj.addProperty("progress", p.progress());
        obj.addProperty("percentage", p.percentage());
        obj.addProperty("onPace", p.onPace());
        obj.addProperty("paceDelta", p.paceDelta());
        return obj;
    }
}
