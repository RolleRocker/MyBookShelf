package com.bookshelf;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Runs the frontend's own sort functions (cut out of static/app.js) in Node against
 * fixed data and checks every sort option of the library and the To buy panel.
 * Skipped, not failed, when Node isn't installed (like the Testcontainers tests without Docker).
 */
@EnabledIf("nodeAvailable")
class FrontendSortTest {

    private static final Path APP_JS = Path.of("static", "app.js");
    private static JsonObject library;
    private static JsonObject toBuy;

    static boolean nodeAvailable() {
        try {
            Process p = new ProcessBuilder("node", "--version").redirectErrorStream(true).start();
            return p.waitFor(10, TimeUnit.SECONDS) && p.exitValue() == 0;
        } catch (IOException | InterruptedException e) {
            return false;
        }
    }

    /** Text of the declaration starting at {@code start}, up to its matching closing brace. */
    private static String block(String src, int start) {
        assertTrue(start >= 0, "function not found in app.js");
        int open = src.indexOf('{', start);
        int depth = 0;
        for (int i = open; i < src.length(); i++) {
            char c = src.charAt(i);
            if (c == '{') depth++;
            else if (c == '}' && --depth == 0) return src.substring(start, i + 1);
        }
        throw new AssertionError("unbalanced block at " + start);
    }

    private static String fn(String js, String name) {
        return block(js, js.indexOf("function " + name + "(")) + "\n";
    }

    // Four library books chosen so each sort option gives a different order.
    private static final String BOOKS = """
        [
          {"title":"beta",  "author":"Zed",  "rating":6,  "createdAt":"2026-03-01T00:00:00Z", "purchasedAt":"2020-01-01", "series":"Cradle", "seriesNumber":2},
          {"title":"Alpha", "author":"adam", "rating":10, "createdAt":"2026-01-01T00:00:00Z", "purchasedAt":null,         "series":null,     "seriesNumber":null},
          {"title":"gamma", "author":"Mia",  "rating":0,  "createdAt":"2026-05-01T00:00:00Z", "purchasedAt":"2024-06-30", "series":" cradle ", "seriesNumber":1},
          {"title":"Delta", "author":null,   "rating":4,  "createdAt":"2025-12-01T00:00:00Z", "purchasedAt":"2018-02-02", "series":"Azure",  "seriesNumber":3}
        ]""";

    // Four To buy groups in the server's order.
    private static final String GROUPS = """
        [
          {"series":"Cradle",    "author":"Will Wight",          "lastPurchasedAt":"2024-01-01", "books":[{"upcoming":false,"releaseDate":"2020-01-01"}]},
          {"series":"ark royal", "author":"Christopher Nuttall", "lastPurchasedAt":null,         "books":[{"upcoming":true,"releaseDate":"2027-03-01"},{"upcoming":true,"releaseDate":"2027-01-05"}]},
          {"series":"Bobiverse", "author":null,                  "lastPurchasedAt":"2025-05-05", "books":[{"upcoming":true,"releaseDate":null}]},
          {"series":"Azure",     "author":"Anna",                "lastPurchasedAt":"2024-01-01", "books":[{"upcoming":true,"releaseDate":"2026-12-20"}]}
        ]""";

    @BeforeAll
    static void runSortsInNode() throws Exception {
        String js = Files.readString(APP_JS, StandardCharsets.UTF_8);
        String html = Files.readString(Path.of("static", "index.html"), StandardCharsets.UTF_8);
        int ct = js.indexOf("const compareText =");
        assertTrue(ct >= 0, "compareText not found");
        String code = "let currentSort = \"\";\n"
            + fn(js, "normalizeSeries") + fn(js, "compareBySeries") + fn(js, "getSortedBooks")
            + js.substring(ct, js.indexOf('\n', ct) + 1) // one line; works with LF and CRLF checkouts
            + fn(js, "nextReleaseDate") + fn(js, "sortSuggestionGroups")
            + "const books = " + BOOKS + ";\nconst groups = " + GROUPS + ";\n"
            // Every option value of both selects, read from index.html
            + "const libraryOptions = " + optionValues(html, "sort-select") + ";\n"
            + "const toBuyOptions = " + optionValues(html, "suggestions-sort") + ";\n"
            + "const library = {}, toBuy = {};\n"
            + "for (const o of libraryOptions) { currentSort = o; library[o] = getSortedBooks(books).map(b => b.title); }\n"
            + "currentSort = 'purchased,asc'; library['purchased,asc'] = getSortedBooks(books).map(b => b.title);\n"
            + "for (const o of toBuyOptions) toBuy[o] = sortSuggestionGroups(groups, o).map(g => g.series);\n"
            + "toBuy['unknown'] = sortSuggestionGroups(groups, 'unknown').map(g => g.series);\n"
            + "process.stdout.write(JSON.stringify({ library, toBuy }));\n";

        Path script = Files.createTempFile("frontend-sort", ".js");
        try {
            Files.writeString(script, code, StandardCharsets.UTF_8);
            Process p = new ProcessBuilder("node", script.toString()).redirectErrorStream(true).start();
            String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            assertTrue(p.waitFor(30, TimeUnit.SECONDS), "node timed out");
            assertEquals(0, p.exitValue(), out);
            JsonObject result = JsonParser.parseString(out).getAsJsonObject();
            library = result.getAsJsonObject("library");
            toBuy = result.getAsJsonObject("toBuy");
        } finally {
            Files.deleteIfExists(script);
        }
    }

    private static String optionValues(String html, String selectId) {
        int start = html.indexOf("<select id=\"" + selectId + "\"");
        assertTrue(start >= 0, selectId + " not found");
        String select = html.substring(start, html.indexOf("</select>", start));
        List<String> values = new ArrayList<>();
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("<option value=\"([^\"]*)\"").matcher(select);
        while (m.find()) values.add("\"" + m.group(1) + "\"");
        return values.toString();
    }

    private static List<String> order(JsonObject results, String option) {
        assertTrue(results.has(option), "no result for option " + option + " (is it still in index.html?)");
        List<String> out = new ArrayList<>();
        results.getAsJsonArray(option).forEach(e -> out.add(e.getAsString()));
        return out;
    }

    // ---- Library (sort-select) ----

    @Test
    void libraryEveryOptionIsCovered() {
        assertEquals(List.of("", "title,asc", "title,desc", "author,asc", "rating,desc", "created,desc",
                "purchased,desc", "series,asc", "purchased,asc"), new ArrayList<>(library.keySet()),
            "a sort option was added or removed: add a test for it here");
    }

    @Test
    void libraryDefaultKeepsServerOrder() {
        assertEquals(List.of("beta", "Alpha", "gamma", "Delta"), order(library, ""));
    }

    @Test
    void libraryTitleIgnoresCase() {
        assertEquals(List.of("Alpha", "beta", "Delta", "gamma"), order(library, "title,asc"));
        assertEquals(List.of("gamma", "Delta", "beta", "Alpha"), order(library, "title,desc"));
    }

    @Test
    void libraryAuthorIgnoresCaseAndPutsMissingAuthorFirst() {
        assertEquals(List.of("Delta", "Alpha", "gamma", "beta"), order(library, "author,asc"));
    }

    @Test
    void libraryHighestRatedFirst() {
        assertEquals(List.of("Alpha", "beta", "Delta", "gamma"), order(library, "rating,desc"));
    }

    @Test
    void libraryRecentlyAddedNewestFirst() {
        assertEquals(List.of("gamma", "beta", "Alpha", "Delta"), order(library, "created,desc"));
    }

    @Test
    void libraryRecentlyBoughtNewestFirstUndatedLast() {
        assertEquals(List.of("gamma", "beta", "Delta", "Alpha"), order(library, "purchased,desc"));
        assertEquals(List.of("Delta", "beta", "gamma", "Alpha"), order(library, "purchased,asc"));
    }

    @Test
    void librarySeriesGroupsTrimmedCaseInsensitiveByNumberUnseriedLast() {
        assertEquals(List.of("Delta", "gamma", "beta", "Alpha"), order(library, "series,asc"));
    }

    // ---- To buy (suggestions-sort) ----

    @Test
    void toBuyEveryOptionIsCovered() {
        assertEquals(List.of("series", "author", "next", "recent", "unknown"), new ArrayList<>(toBuy.keySet()),
            "a To buy sort option was added or removed: add a test for it here");
    }

    @Test
    void toBuySeriesAtoZIgnoringCase() {
        assertEquals(List.of("ark royal", "Azure", "Bobiverse", "Cradle"), order(toBuy, "series"));
    }

    @Test
    void toBuyAuthorThenSeriesMissingAuthorLast() {
        assertEquals(List.of("Azure", "ark royal", "Cradle", "Bobiverse"), order(toBuy, "author"));
    }

    @Test
    void toBuyNextReleaseEarliestUpcomingFirstUndatedAfterAtoZ() {
        assertEquals(List.of("Azure", "ark royal", "Bobiverse", "Cradle"), order(toBuy, "next"));
    }

    @Test
    void toBuyRecentlyBoughtNewestFirstTiesBySeriesUndatedLast() {
        assertEquals(List.of("Bobiverse", "Azure", "Cradle", "ark royal"), order(toBuy, "recent"));
    }

    @Test
    void toBuyUnknownSortKeepsServerOrder() {
        assertEquals(List.of("Cradle", "ark royal", "Bobiverse", "Azure"), order(toBuy, "unknown"));
    }
}
