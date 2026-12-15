package com.bookshelf;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/**
 * Static regression checks for UI bugs found in the usability review. There is no JS test
 * runner in this project, so these read static/app.js and static/style.css directly; the
 * behaviour itself was verified in a browser.
 */
public class FrontendUiTest {

    private static final Path STATIC_DIR = Path.of("static");

    private static String read(String file) throws IOException {
        return Files.readString(STATIC_DIR.resolve(file), StandardCharsets.UTF_8);
    }

    /** Text of the block starting at {@code start}, up to its matching closing brace. */
    private static String block(String src, int start) {
        int open = src.indexOf('{', start);
        int depth = 0;
        for (int i = open; i < src.length(); i++) {
            char c = src.charAt(i);
            if (c == '{') depth++;
            else if (c == '}' && --depth == 0) return src.substring(start, i + 1);
        }
        throw new AssertionError("unbalanced block at " + start);
    }

    private static String listenerBody(String js, String target, String event) {
        int i = js.indexOf(target + ".addEventListener(\"" + event + "\"");
        assertTrue(i >= 0, target + " " + event + " listener missing");
        return block(js, i);
    }

    // --- Bug 1: Enter with an invalid ISBN showed no error ---

    @Test
    void enterKeyHandlerDoesNotClearTheErrorItJustShowed() throws IOException {
        String keydown = listenerBody(read("app.js"), "isbnInput", "keydown");
        assertTrue(keydown.contains("addBook()"), keydown);
        assertFalse(keydown.contains("isbnError.hidden = true"),
            "clearing the error in the same keydown that ran addBook() hides it immediately: " + keydown);
    }

    @Test
    void isbnErrorIsClearedWhenTheUserEdits() throws IOException {
        assertTrue(listenerBody(read("app.js"), "isbnInput", "input").contains("isbnError.hidden = true"));
    }

    // --- Bug 2: elements with the hidden attribute stayed visible ---

    @Test
    void hiddenAttributeAlwaysWinsOverComponentDisplayRules() throws IOException {
        Matcher m = Pattern.compile("(?m)^\\[hidden\\]\\s*\\{([^}]*)\\}").matcher(read("style.css"));
        assertTrue(m.find(), "global [hidden] rule missing from style.css");
        assertTrue(m.group(1).replaceAll("\\s+", " ").contains("display: none !important"), m.group(1));
    }

    @Test
    void everyPageUsesTheSharedStylesheet() throws IOException {
        // The global [hidden] rule only helps pages that load style.css
        for (String page : List.of("index.html", "login.html")) {
            assertTrue(read(page).contains("href=\"/style.css\""), page);
        }
    }

    @Test
    void hiddenElementsAreShownViaTheHiddenProperty() throws IOException {
        // With [hidden] forced to display:none, showing an element via style.display alone
        // would no longer work. Every hidden-by-default element must be revealed with .hidden.
        String js = read("app.js") + read("login.js");
        List<String> offenders = new ArrayList<>();
        for (String page : List.of("index.html", "login.html")) {
            Matcher m = Pattern.compile("<[^>]*\\bid=\"([^\"]+)\"[^>]*\\shidden[\\s>]").matcher(read(page));
            while (m.find()) {
                String id = m.group(1);
                if (Pattern.compile("getElementById\\([\"']" + Pattern.quote(id) + "[\"']\\)\\.style\\.display").matcher(js).find()) {
                    offenders.add(page + "#" + id);
                }
            }
        }
        assertEquals(List.of(), offenders);
    }

    // --- Bug 3: a stale username hid dev mode ---

    @Test
    void devModeIsCheckedEvenWhenAUsernameIsStored() throws IOException {
        String js = read("app.js");
        int setup = js.indexOf("(function setupAuth()");
        assertTrue(setup >= 0);
        String body = block(js, setup);
        int devCheck = body.indexOf("enableDevModeIfAuthDisabled(");
        int authBranch = body.indexOf("if (!isAuthenticated())");
        assertTrue(devCheck >= 0 && authBranch >= 0, body);
        assertTrue(devCheck < authBranch, "dev-mode check must not depend on the stored username: " + body);
    }

    @Test
    void devModeHidesLogoutAndDropsTheStaleUsername() throws IOException {
        String js = read("app.js");
        String fn = block(js, js.indexOf("async function enableDevModeIfAuthDisabled("));
        assertTrue(fn.contains("logoutBtn.style.display = \"none\""), fn);
        assertTrue(fn.contains("localStorage.removeItem(\"username\")"), fn);
        assertTrue(fn.indexOf("authRequired !== false") < fn.indexOf("logoutBtn.style.display"),
            "only in dev mode: " + fn);
    }

    // --- Bug 4: Escape didn't close the stats panel ---

    @Test
    void escapeClosesTheStatsPanel() throws IOException {
        String js = read("app.js");
        int i = js.indexOf("if (e.key === \"Escape\")");
        assertTrue(i >= 0);
        String handler = block(js, i);
        assertTrue(handler.contains("stats-panel") && handler.contains("toggleStats()"), handler);
    }

    // --- Layout and flow (review items 5-13) ---

    @Test
    void statsPanelLivesInTheMainColumn() throws IOException {
        String html = read("index.html");
        int main = html.indexOf("<main class=\"shelf-container\">");
        int stats = html.indexOf("id=\"stats-panel\"");
        assertTrue(main >= 0 && stats > main, "stats panel must not push the sidebar down");
    }

    @Test
    void secondaryActionsLiveInTheMoreMenu() throws IOException {
        String html = read("index.html");
        int menu = html.indexOf("id=\"toolbar-menu\"");
        assertTrue(menu >= 0 && html.substring(menu, menu + 200).contains(" hidden"), "menu starts closed");
        String menuBlock = html.substring(menu, html.indexOf("</div>", menu));
        for (String id : List.of("export-btn", "import-btn", "refresh-library-btn")) {
            assertTrue(menuBlock.contains("id=\"" + id + "\""), id + " should be in the More menu");
        }
        String js = read("app.js");
        int esc = js.indexOf("if (e.key === \"Escape\")");
        assertTrue(block(js, esc).contains("closeToolbarMenu()"), "Escape closes the menu");
    }

    @Test
    void writeControlsSelectorOnlyNamesRealElements() throws IOException {
        Matcher m = Pattern.compile("const WRITE_CONTROLS = \"([^\"]+)\"").matcher(read("app.js"));
        assertTrue(m.find());
        String html = read("index.html");
        for (String sel : m.group(1).split(",\\s*")) {
            assertTrue(html.contains("id=\"" + sel.substring(1) + "\""), sel + " does not exist (was #refresh-btn)");
        }
    }

    @Test
    void filtersStayInsideTheOpenShelf() throws IOException {
        // These used to call renderFilteredBooks(), which shows the whole library and
        // silently left the shelf being viewed.
        String js = read("app.js");
        List<String> handlers = List.of(
            block(js, js.indexOf("function setFilter(")),
            listenerBody(js, "searchInput", "input"),
            listenerBody(js, "groupToggle", "click"),
            listenerBody(js, "sortSelect", "change"),
            block(js, js.indexOf("document.getElementById(\"clear-tag-filter\").addEventListener")));
        for (String h : handlers) {
            assertTrue(h.contains("refreshCurrentView()") && !h.contains("renderFilteredBooks()"), h);
        }
        String refresh = block(js, js.indexOf("function refreshCurrentView("));
        assertTrue(refresh.contains("if (activeShelfId)") && refresh.contains("renderShelfView()"), refresh);
    }

    @Test
    void openShelfHasAHeadingAndItsOwnCounts() throws IOException {
        String js = read("app.js");
        String view = block(js, js.indexOf("function renderShelfView("));
        assertTrue(view.contains("updateCounts(books)") && view.contains("renderViewHeading("), view);
        assertTrue(read("index.html").contains("id=\"view-heading\""));
    }

    @Test
    void groupByAuthorSortsBySurnameAndPacksSections() throws IOException {
        String js = read("app.js");
        String grouped = block(js, js.indexOf("function renderBooksGrouped("));
        assertTrue(grouped.contains("authorSortKey("), "authors must be ordered by surname");
        assertTrue(grouped.contains("span ${span}"), "small author sections share a row");
        Matcher m = Pattern.compile("\\.book-grid\\.grouped\\s*\\{([^}]*)\\}").matcher(read("style.css"));
        assertTrue(m.find());
        assertFalse(m.group(1).contains("dense"), "dense packing breaks the alphabetical order");
    }

    @Test
    void deleteOffersUndoInsteadOfAConfirmDialog() throws IOException {
        String js = read("app.js");
        String delete = block(js, js.indexOf("function deleteBook("));
        assertFalse(delete.contains("confirm("), delete);
        assertTrue(delete.contains("pendingDeletes.set(") && delete.contains("label: \"Undo\""), delete);
        String pagehide = listenerBody(js, "window", "pagehide");
        assertTrue(pagehide.contains("keepalive: true"), "leaving the page during the undo window still deletes");
        // Books waiting to be deleted are hidden everywhere
        for (String fn : List.of("function getFilteredBooks(", "function renderBooks(", "function updateCounts(",
                "function renderShelfView(")) {
            assertTrue(block(js, js.indexOf(fn)).contains("!pendingDeletes.has("), fn);
        }
    }

    @Test
    void shelfCheckboxesOverrideTheGenericFormRules() throws IOException {
        String css = read("style.css");
        Matcher label = Pattern.compile("\\.form-group \\.shelf-cb-label\\s*\\{([^}]*)\\}").matcher(css);
        Matcher box = Pattern.compile("\\.form-group \\.shelf-cb\\s*\\{([^}]*)\\}").matcher(css);
        assertTrue(label.find() && label.group(1).contains("display: flex") && label.group(1).contains("text-transform: none"));
        assertTrue(box.find() && box.group(1).contains("width: auto"));
    }

    @Test
    void coverPlaceholderShowsTheTitle() throws IOException {
        String js = read("app.js");
        String card = block(js, js.indexOf("function createBookCard("));
        assertTrue(card.contains("cover-placeholder-title"), card.substring(0, 200));
    }

    @Test
    void failedShelfThumbnailsBecomeColourTiles() throws IOException {
        String js = read("app.js");
        int i = js.indexOf("card.querySelectorAll(\".collage-img\")");
        assertTrue(block(js, i).contains("img.replaceWith("), "a src-less <img> still shows a broken-image icon");
    }

    // --- Contrast (WCAG AA: 4.5:1 for normal-size text) ---

    private static double luminance(String hex) {
        double[] c = new double[3];
        for (int k = 0; k < 3; k++) {
            double v = Integer.parseInt(hex.substring(1 + 2 * k, 3 + 2 * k), 16) / 255.0;
            c[k] = v <= 0.03928 ? v / 12.92 : Math.pow((v + 0.055) / 1.055, 2.4);
        }
        return 0.2126 * c[0] + 0.7152 * c[1] + 0.0722 * c[2];
    }

    private static double contrast(String a, String b) {
        double la = luminance(a), lb = luminance(b);
        return (Math.max(la, lb) + 0.05) / (Math.min(la, lb) + 0.05);
    }

    private static String token(String css, String name) {
        Matcher m = Pattern.compile("--" + name + ":\\s*(#[0-9a-fA-F]{6})").matcher(css);
        assertTrue(m.find(), name);
        return m.group(1);
    }

    @Test
    void textColoursMeetWcagAaOnEveryBackground() throws IOException {
        String css = read("style.css");
        for (String fg : List.of("text-primary", "text-secondary", "text-dim")) {
            for (String bg : List.of("bg-deep", "bg-panel", "bg-card", "bg-card-hover", "bg-modal", "bg-card-plus")) {
                double ratio = contrast(token(css, fg), token(css, bg));
                assertTrue(ratio >= 4.5, String.format("--%s on --%s is %.2f:1", fg, bg, ratio));
            }
        }
    }

    @Test
    void contrastHelperSelfCheck() {
        assertEquals(21.0, contrast("#000000", "#ffffff"), 0.01);
        assertEquals(1.0, contrast("#777777", "#777777"), 0.01);
    }

    // --- To buy panel ---

    @Test
    void toBuyPanelElementsExistInIndexHtml() throws IOException {
        String html = read("index.html");
        for (String id : List.of("suggestions-toggle", "suggestions-panel", "suggestions-filter",
                "suggestions-list", "series-book-dialog", "series-book-form")) {
            assertTrue(html.contains("id=\"" + id + "\""), id);
        }
        for (String v : List.of("all", "out", "upcoming")) {
            assertTrue(Pattern.compile("name=\"suggestions-status\"[^>]*value=\"" + v + "\"").matcher(html).find(), v);
        }
    }

    @Test
    void everyLibrarySortOptionIsHandledByGetSortedBooks() throws IOException {
        // The library sorts client-side: an option getSortedBooks doesn't know leaves the order unchanged
        String html = read("index.html");
        String select = html.substring(html.indexOf("<select id=\"sort-select\""), html.indexOf("</select>", html.indexOf("<select id=\"sort-select\"")));
        String js = read("app.js");
        String fn = block(js, js.indexOf("function getSortedBooks("));
        java.util.regex.Matcher m = Pattern.compile("<option value=\"([a-z]+),").matcher(select);
        int n = 0;
        while (m.find()) {
            String field = m.group(1);
            n++;
            if (field.equals("series")) continue; // handled by compareBySeries
            assertTrue(fn.contains("field === \"" + field + "\""), "getSortedBooks handles " + field);
        }
        assertTrue(n >= 6, "found the sort options");
    }

    @Test
    void shelfSortHasRecentlyBought() throws IOException {
        String html = read("index.html");
        int start = html.indexOf("<select id=\"shelf-sort\"");
        String select = html.substring(start, html.indexOf("</select>", start));
        assertTrue(select.contains("<option value=\"purchased,desc\">"), "shelf sort: recently bought");
    }

    @Test
    void editDialogAndLibrarySortHavePurchaseDate() throws IOException {
        String html = read("index.html");
        assertTrue(Pattern.compile("<input[^>]*type=\"date\"[^>]*id=\"edit-purchased\"|<input[^>]*id=\"edit-purchased\"[^>]*type=\"date\"").matcher(html).find(), "edit-purchased date input");
        assertTrue(html.contains("<option value=\"purchased,desc\">"), "library sort: recently bought");
        String js = read("app.js");
        assertTrue(js.contains("updates.purchasedAt"), "edit form sends purchasedAt");
    }

    @Test
    void toBuyPanelHasSortSelect() throws IOException {
        String html = read("index.html");
        assertTrue(html.contains("id=\"suggestions-sort\""), "suggestions-sort select");
        for (String v : List.of("series", "author", "next", "recent")) {
            assertTrue(Pattern.compile("<option value=\"" + v + "\"").matcher(html).find(), v);
        }
        String js = read("app.js");
        assertTrue(Pattern.compile("getElementById\\(\"suggestions-sort\"\\)\\??\\.addEventListener\\(\"change\"").matcher(js).find(),
                "sort change listener");
    }

    @Test
    void toBuyPanelListenersAreRegistered() throws IOException {
        String js = read("app.js");
        for (String id : List.of("suggestions-toggle", "series-book-form")) {
            assertTrue(Pattern.compile("getElementById\\(\"" + id + "\"\\)\\??\\.addEventListener").matcher(js).find(), id);
        }
    }

    @Test
    void audiblePlusTitlesGetTheirOwnCardStyle() throws IOException {
        String js = read("app.js");
        assertTrue(js.contains("const PLUS_TAG = \"Audible Plus\""), "PLUS_TAG constant");
        String card = block(js, js.indexOf("function createBookCard("));
        assertTrue(card.contains("plus-title"), "card gets the plus-title class");
        assertTrue(card.contains("PLUS_TAG"), "card checks the Audible Plus tag");
        String css = read("style.css");
        assertTrue(css.contains(".book-card.plus-title"), "plus card style");
        assertTrue(css.contains(".subject-tag.plus"), "plus tag style");
        double ratio = contrast(token(css, "plus"), token(css, "bg-card-plus"));
        assertTrue(ratio >= 4.5, String.format("--plus on --bg-card-plus is %.2f:1", ratio));
    }

    @Test
    void blockHelperSelfCheck() {
        assertEquals("f(x) { a { b } }", block("f(x) { a { b } } tail", 0));
    }
}
