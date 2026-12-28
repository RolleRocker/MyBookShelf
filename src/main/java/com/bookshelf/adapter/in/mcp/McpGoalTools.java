package com.bookshelf.adapter.in.mcp;

import com.bookshelf.domain.exception.BookValidationException;
import com.bookshelf.domain.exception.DuplicateGoalException;
import com.bookshelf.domain.model.GoalProgress;
import com.bookshelf.domain.service.GoalService;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/** The MCP tools for reading goals. All goal rules are in {@link GoalService}. */
class McpGoalTools {

    private static final String NOT_AVAILABLE = "Reading goals are not available.";

    private final GoalService goalService;

    McpGoalTools(GoalService goalService) {
        this.goalService = goalService;
    }

    String listGoals(JsonObject args) {
        if (goalService == null) return NOT_AVAILABLE;
        try {
            McpBookTools.rejectUnknown(args, Set.of());
        } catch (IllegalArgumentException e) {
            return e.getMessage();
        }
        List<GoalProgress> goals = goalService.list();
        if (goals.isEmpty()) return "No reading goals.";
        StringBuilder sb = new StringBuilder("Reading goals (finished books per year):\n");
        for (GoalProgress goal : goals) sb.append("- ").append(format(goal)).append("\n");
        return sb.toString().trim();
    }

    String setGoal(JsonObject args) {
        if (goalService == null) return NOT_AVAILABLE;
        try {
            McpBookTools.rejectUnknown(args, Set.of("year", "target"));
            Integer givenYear = wholeNumber(args, "year");
            int year = givenYear != null ? givenYear : goalService.currentYear();
            Integer target = wholeNumber(args, "target");
            if (target == null) return "Nothing changed: target is required.";

            // Read as a number now: the in-memory repository changes the goal object itself.
            Optional<Integer> before = goalService.find(year).map(g -> g.goal().getTarget());
            if (before.isEmpty()) return "Goal set:\n" + format(goalService.create(year, target));
            return goalService.update(year, target)
                .map(goal -> "Goal changed from " + before.get() + " books:\n" + format(goal))
                .orElse("Nothing changed: the goal no longer exists.");
        } catch (BookValidationException | DuplicateGoalException | IllegalArgumentException e) {
            return "Nothing changed: " + e.getMessage();
        }
    }

    private String format(GoalProgress g) {
        int year = g.goal().getYear();
        int target = g.goal().getTarget();
        int books = Math.abs(g.paceDelta());
        String state;
        if (g.progress() >= target) {
            state = "reached";
        } else if (year < goalService.currentYear()) {
            state = books + " short";
        } else if (year > goalService.currentYear()) {
            state = "not started yet";
        } else if (g.paceDelta() == 0) {
            state = "on pace";
        } else {
            state = books + (g.onPace() ? " ahead of pace" : " behind pace");
        }
        return year + ": " + g.progress() + " of " + target + " books (" + g.percentage() + "%), " + state;
    }

    private static Integer wholeNumber(JsonObject args, String key) {
        String text = McpBookTools.text(args, key);
        if (text == null) return null;
        try {
            return new BigDecimal(text).intValueExact();
        } catch (NumberFormatException | ArithmeticException e) {
            throw new IllegalArgumentException(key + " must be a whole number");
        }
    }

    // ---- definitions ----

    static JsonObject setGoalSchema() {
        JsonObject props = new JsonObject();
        McpBookTools.prop(props, "target", "integer", "Number of books to finish that year, at least 1");
        McpBookTools.prop(props, "year", "integer", "The year, 2000 to 2100 (default: this year)");
        JsonObject schema = McpBookTools.schema(props);
        JsonArray required = new JsonArray();
        required.add("target");
        schema.add("required", required);
        return schema;
    }
}
