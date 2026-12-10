package com.bookshelf;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * Static check of the frontend's session handling. The token lives in an HttpOnly cookie,
 * so page scripts must never store it, read it, or send it themselves — and must not stop
 * the browser from sending the cookie.
 */
public class FrontendAuthTest {

    private static final Path STATIC_DIR = Path.of("static");
    private static final Path APP_JS = STATIC_DIR.resolve("app.js");

    private static final Pattern STORES_TOKEN =
        Pattern.compile("(localStorage|sessionStorage)\\.setItem\\(\\s*['\"`]token['\"`]");
    private static final Pattern READS_RESPONSE_TOKEN = Pattern.compile("\\.data\\.token\\b|\\bdata\\[['\"]token['\"]\\]");
    private static final Pattern SENDS_AUTH_HEADER = Pattern.compile("Authorization|['\"`]Bearer ");
    private static final Pattern DROPS_COOKIES = Pattern.compile("credentials\\s*:\\s*['\"`]omit['\"`]");
    private static final Pattern WRITES_COOKIE = Pattern.compile("document\\.cookie");

    /** Our own scripts (vendored minified libraries are skipped). */
    private static List<Path> ownScripts() throws IOException {
        try (Stream<Path> s = Files.walk(STATIC_DIR)) {
            return s.filter(p -> p.toString().endsWith(".js"))
                .filter(p -> !p.startsWith(STATIC_DIR.resolve("lib")))
                .toList();
        }
    }

    private static List<String> offenders(Pattern pattern) throws IOException {
        List<String> found = new ArrayList<>();
        for (Path p : ownScripts()) {
            String[] lines = Files.readString(p, StandardCharsets.UTF_8).split("\n");
            for (int i = 0; i < lines.length; i++) {
                if (pattern.matcher(lines[i]).find()) found.add(p + ":" + (i + 1) + ": " + lines[i].trim());
            }
        }
        return found;
    }

    private static String functionBody(String js, String signature) {
        int start = js.indexOf(signature);
        assertTrue(start >= 0, signature + " missing");
        return js.substring(start, js.indexOf("\n}", start));
    }

    @Test
    void precondition_scriptsFound() throws IOException {
        List<Path> scripts = ownScripts();
        assertTrue(scripts.contains(APP_JS) && scripts.contains(STATIC_DIR.resolve("login.js")), scripts.toString());
    }

    @Test
    void tokenIsNeverStoredInWebStorage() throws IOException {
        assertEquals(List.of(), offenders(STORES_TOKEN), "XSS could read a token stored in web storage");
        assertEquals(List.of(), offenders(READS_RESPONSE_TOKEN), "the page must not handle the token at all");
    }

    @Test
    void browserCodeNeverSendsTheTokenItself() throws IOException {
        assertEquals(List.of(), offenders(SENDS_AUTH_HEADER), "the HttpOnly cookie authenticates the browser");
        assertEquals(List.of(), offenders(WRITES_COOKIE), "the session cookie is set and cleared by the server only");
    }

    @Test
    void noFetchDropsTheSessionCookie() throws IOException {
        assertEquals(List.of(), offenders(DROPS_COOKIES));
    }

    @Test
    void apiHelpersSendUserToLoginOn401() throws IOException {
        String js = Files.readString(APP_JS, StandardCharsets.UTF_8);
        for (String fn : List.of("async function apiGet(", "async function apiPost(", "async function apiPut(",
                "async function apiDelete(")) {
            assertTrue(functionBody(js, fn).contains("handleAuthExpired()"), fn);
        }
    }

    @Test
    void logoutAsksTheServerToClearTheCookie() throws IOException {
        String js = Files.readString(APP_JS, StandardCharsets.UTF_8);
        int logout = js.indexOf("logoutBtn.addEventListener");
        assertTrue(logout >= 0);
        String handler = js.substring(logout, js.indexOf("});", logout));
        assertTrue(handler.contains("\"/auth/logout\"") && handler.contains("method: \"POST\""), handler);
    }

    @Test
    void detectorsActuallyDetect() {
        // Self-check so the scans above can't pass vacuously.
        assertTrue(STORES_TOKEN.matcher("localStorage.setItem('token', result.data.token);").find());
        assertTrue(STORES_TOKEN.matcher("sessionStorage.setItem(\"token\", t)").find());
        assertFalse(STORES_TOKEN.matcher("localStorage.setItem('username', u)").find());
        assertTrue(READS_RESPONSE_TOKEN.matcher("var t = result.data.token;").find());
        assertTrue(SENDS_AUTH_HEADER.matcher("h[\"Authorization\"] = \"Bearer \" + token;").find());
        assertTrue(DROPS_COOKIES.matcher("fetch(u, { credentials: \"omit\" })").find());
        assertTrue(WRITES_COOKIE.matcher("document.cookie = 'x=1'").find());
    }
}
