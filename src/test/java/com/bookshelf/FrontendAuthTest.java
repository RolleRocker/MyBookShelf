package com.bookshelf;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/**
 * Static check of static/app.js: every fetch() to a protected API path must pass headers,
 * otherwise the request goes out without the Bearer token and the server answers 401.
 * (Regression test: apiGet() used to call fetch(path) with no headers.)
 */
public class FrontendAuthTest {

    private static final Path APP_JS = Path.of("static", "app.js");
    /** Path prefixes that AuthMiddleware protects (see App.createAuthMiddleware). */
    private static final Pattern PROTECTED_API = Pattern.compile("[\"'`/](books|shelves|goals|mcp)\\b");

    /** Returns the argument text of every fetch( ... ) call, matching parentheses. */
    static List<String> fetchCalls(String js) {
        List<String> calls = new ArrayList<>();
        int i = 0;
        while ((i = js.indexOf("fetch(", i)) >= 0) {
            if (i > 0 && (Character.isLetterOrDigit(js.charAt(i - 1)) || js.charAt(i - 1) == '_')) {
                i += 6;
                continue; // e.g. prefetch(
            }
            int start = i + 6;
            int depth = 1;
            int j = start;
            while (j < js.length() && depth > 0) {
                char c = js.charAt(j);
                if (c == '(') depth++;
                else if (c == ')') depth--;
                j++;
            }
            calls.add(js.substring(start, j - 1));
            i = j;
        }
        return calls;
    }

    private static boolean isProtectedApiCall(String args) {
        String firstArg = args.split(",", 2)[0];
        // apiGet/apiPost/... pass a variable `path`; treat API + <variable> as protected too
        return PROTECTED_API.matcher(firstArg).find() || firstArg.contains("API + path") || firstArg.trim().equals("url");
    }

    @Test
    void everyProtectedFetchSendsHeaders() throws IOException {
        String js = Files.readString(APP_JS, StandardCharsets.UTF_8);
        List<String> calls = fetchCalls(js);
        assertTrue(calls.size() >= 10, "precondition: expected to find app.js fetch calls, found " + calls.size());

        List<String> offenders = new ArrayList<>();
        for (String args : calls) {
            if (isProtectedApiCall(args) && !args.contains("headers")) {
                offenders.add("fetch(" + args.replaceAll("\\s+", " ") + ")");
            }
        }
        assertTrue(offenders.isEmpty(), "fetch() without Authorization headers: " + offenders);
    }

    @Test
    void apiGetSendsTheToken() throws IOException {
        String js = Files.readString(APP_JS, StandardCharsets.UTF_8);
        int start = js.indexOf("async function apiGet(");
        assertTrue(start >= 0);
        String body = js.substring(start, js.indexOf("\n}", start));
        assertTrue(body.contains("headers: tokenHeaders()"), body);
        assertTrue(body.contains("handleAuthExpired()"), "401 should send the user to login: " + body);
    }

    @Test
    void tokenHelpersReadTheStoredToken() throws IOException {
        String js = Files.readString(APP_JS, StandardCharsets.UTF_8);
        for (String fn : List.of("function tokenHeaders()", "function authHeaders()")) {
            int start = js.indexOf(fn);
            assertTrue(start >= 0, fn + " missing");
            String body = js.substring(start, js.indexOf("\n}", start));
            assertTrue(body.contains("getToken()") && body.contains("\"Bearer \""), body);
        }
    }

    @Test
    void scannerDetectsMissingHeaders() {
        // Self-check so the scan above can't pass vacuously.
        List<String> calls = fetchCalls(
            "a = await fetch(API + path);\n"
            + "b = await fetch(`${API}/goals/${y}`, { headers: tokenHeaders() });\n"
            + "c = await fetch(\"/auth/config\").then((r) => r.json());\n"
            + "prefetch(x);");
        assertEquals(List.of("API + path", "`${API}/goals/${y}`, { headers: tokenHeaders() }", "\"/auth/config\""), calls);
        assertTrue(isProtectedApiCall(calls.get(0)) && !calls.get(0).contains("headers"));
        assertTrue(isProtectedApiCall(calls.get(1)) && calls.get(1).contains("headers"));
        assertFalse(isProtectedApiCall(calls.get(2)), "/auth/config is public");
    }
}
