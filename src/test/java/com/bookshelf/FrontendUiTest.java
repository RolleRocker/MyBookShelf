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

    @Test
    void blockHelperSelfCheck() {
        assertEquals("f(x) { a { b } }", block("f(x) { a { b } } tail", 0));
    }
}
