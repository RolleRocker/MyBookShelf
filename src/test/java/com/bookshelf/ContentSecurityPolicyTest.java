package com.bookshelf;

import static org.junit.jupiter.api.Assertions.*;

import com.bookshelf.adapter.out.auth.JwtUtil;
import com.bookshelf.framework.http.HttpServer;
import com.bookshelf.framework.http.ResponseWriter;
import com.bookshelf.framework.http.Router;
import com.bookshelf.framework.http.StaticFileHandler;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Guards against the CSP silently breaking the frontend. Browser-free: it checks the policy
 * against what the static files actually do (inline scripts, inline handlers, WebAssembly,
 * Google Identity Services) and that the served pages carry the policy.
 */
public class ContentSecurityPolicyTest {

    private static final Path STATIC_DIR = Path.of("static");
    private static final String GSI_CLIENT = "https://accounts.google.com/gsi/client";

    private static HttpServer server;
    private static HttpClient client;
    private static int port;

    @BeforeAll
    static void startServer() throws Exception {
        Router router = new Router();
        router.setFallbackHandler(new StaticFileHandler(STATIC_DIR)::handle);
        server = new HttpServer(0, router, App.createAuthMiddleware(new JwtUtil("test-secret"), null));
        server.start();
        port = server.getPort();
        client = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();
        for (int i = 0; i < 50; i++) {
            try (java.net.Socket s = new java.net.Socket("localhost", port)) {
                return;
            } catch (IOException e) {
                Thread.sleep(50);
            }
        }
        throw new RuntimeException("Server did not start");
    }

    @AfterAll
    static void stopServer() {
        if (server != null) server.stop();
    }

    // --- Helpers ---

    private static Map<String, List<String>> directives() {
        Map<String, List<String>> map = new HashMap<>();
        for (String part : ResponseWriter.CONTENT_SECURITY_POLICY.split(";")) {
            String[] tokens = part.trim().split("\\s+");
            if (tokens.length == 0 || tokens[0].isEmpty()) continue;
            map.put(tokens[0], Arrays.asList(tokens).subList(1, tokens.length));
        }
        return map;
    }

    private static List<String> sources(String directive) {
        Map<String, List<String>> d = directives();
        return d.containsKey(directive) ? d.get(directive) : d.getOrDefault("default-src", List.of());
    }

    /** Mirrors CSP source matching for the forms we use: exact URL or path prefix ending in '/'. */
    private static boolean allows(String directive, String url) {
        for (String src : sources(directive)) {
            if (src.equals(url)) return true;
            if (src.endsWith("/") && url.startsWith(src)) return true;
        }
        return false;
    }

    private static List<Path> staticFiles(String extension) throws IOException {
        try (Stream<Path> s = Files.walk(STATIC_DIR)) {
            return s.filter(p -> p.toString().endsWith(extension)).toList();
        }
    }

    private static String read(Path p) throws IOException {
        return Files.readString(p, StandardCharsets.UTF_8);
    }

    private static boolean anyStaticJsContains(String needle) throws IOException {
        for (Path p : staticFiles(".js")) {
            if (read(p).contains(needle)) return true;
        }
        return false;
    }

    private HttpResponse<String> get(String path) throws Exception {
        return client.send(
            HttpRequest.newBuilder().uri(URI.create("http://localhost:" + port + path)).GET().build(),
            HttpResponse.BodyHandlers.ofString());
    }

    // --- Policy shape ---

    @Test
    void scriptSrcForbidsInlineAndEval() {
        List<String> scriptSrc = sources("script-src");
        assertFalse(scriptSrc.contains("'unsafe-inline'"));
        assertFalse(scriptSrc.contains("'unsafe-eval'"));
        assertFalse(scriptSrc.contains("*"));
        assertFalse(scriptSrc.contains("data:"));
        assertFalse(scriptSrc.contains("https:"));
    }

    @Test
    void clickjackingAndPluginsAreBlocked() {
        assertEquals(List.of("'none'"), directives().get("frame-ancestors"));
        assertEquals(List.of("'none'"), directives().get("object-src"));
    }

    // --- Policy matches what the frontend needs ---

    @Test
    void webAssemblyCompilationIsAllowedWhenTheScannerUsesIt() throws IOException {
        assertTrue(anyStaticJsContains("WebAssembly.instantiate"),
            "precondition: zbar-wasm instantiates WebAssembly");
        assertTrue(sources("script-src").contains("'wasm-unsafe-eval'"),
            "without 'wasm-unsafe-eval' the barcode scanner cannot compile its WebAssembly");
    }

    @Test
    void googleIdentityServicesIsAllowedWhenTheLoginPageUsesIt() throws IOException {
        assertTrue(anyStaticJsContains(GSI_CLIENT), "precondition: login page loads GIS");
        assertTrue(allows("script-src", GSI_CLIENT), "GIS script");
        assertTrue(allows("frame-src", "https://accounts.google.com/gsi/button"), "GIS button iframe");
        assertTrue(allows("connect-src", "https://accounts.google.com/gsi/status"), "GIS XHR");
        assertTrue(allows("style-src", "https://accounts.google.com/gsi/style"), "GIS stylesheet");
    }

    @Test
    void googleFontsAreAllowedWhenIndexUsesThem() throws IOException {
        String index = read(STATIC_DIR.resolve("index.html"));
        assertTrue(index.contains("https://fonts.googleapis.com/css2"), "precondition");
        assertTrue(sources("style-src").contains("https://fonts.googleapis.com"));
        assertTrue(sources("font-src").contains("https://fonts.gstatic.com"));
    }

    // --- Static files must not rely on anything the policy blocks ---

    private static final Pattern SCRIPT_TAG = Pattern.compile("<script\\b([^>]*)>", Pattern.CASE_INSENSITIVE);
    private static final Pattern SRC_ATTR = Pattern.compile("\\bsrc\\s*=\\s*[\"']([^\"']*)[\"']", Pattern.CASE_INSENSITIVE);
    // An HTML tag carrying an on*="..." attribute, e.g. <img onerror="...">
    private static final Pattern INLINE_HANDLER = Pattern.compile("<[a-zA-Z][^>]*\\son[a-z]+\\s*=", Pattern.CASE_INSENSITIVE);

    @Test
    void htmlHasNoInlineScripts() throws IOException {
        List<String> offenders = new ArrayList<>();
        for (Path html : staticFiles(".html")) {
            Matcher m = SCRIPT_TAG.matcher(read(html));
            while (m.find()) {
                if (!SRC_ATTR.matcher(m.group(1)).find()) offenders.add(html + ": " + m.group());
            }
        }
        assertTrue(offenders.isEmpty(), "inline <script> blocks are blocked by the CSP: " + offenders);
    }

    @Test
    void htmlScriptSourcesAreAllowedByPolicy() throws IOException {
        List<String> offenders = new ArrayList<>();
        for (Path html : staticFiles(".html")) {
            Matcher m = SCRIPT_TAG.matcher(read(html));
            while (m.find()) {
                Matcher src = SRC_ATTR.matcher(m.group(1));
                if (!src.find()) continue;
                String url = src.group(1);
                boolean sameOrigin = url.startsWith("/") && !url.startsWith("//");
                if (!sameOrigin && !allows("script-src", url)) offenders.add(html + ": " + url);
            }
        }
        assertTrue(offenders.isEmpty(), "script sources not allowed by script-src: " + offenders);
    }

    @Test
    void noInlineEventHandlersInHtmlOrJsTemplates() throws IOException {
        List<Path> files = new ArrayList<>(staticFiles(".html"));
        for (Path js : staticFiles(".js")) {
            if (!js.startsWith(STATIC_DIR.resolve("lib"))) files.add(js); // skip vendored minified libs
        }
        List<String> offenders = new ArrayList<>();
        for (Path f : files) {
            String[] lines = read(f).split("\n");
            for (int i = 0; i < lines.length; i++) {
                if (INLINE_HANDLER.matcher(lines[i]).find() || lines[i].contains("javascript:")) {
                    offenders.add(f + ":" + (i + 1) + ": " + lines[i].trim());
                }
            }
        }
        assertTrue(offenders.isEmpty(), "inline handlers are blocked by the CSP; use addEventListener: " + offenders);
    }

    @Test
    void inlineHandlerDetectorActuallyDetects() {
        // Self-check so the scan above can't pass vacuously.
        assertTrue(INLINE_HANDLER.matcher("<img src=\"x\" onerror=\"alert(1)\">").find());
        assertTrue(INLINE_HANDLER.matcher("`<button class=\"b\" onclick='go()'>`").find());
        assertFalse(INLINE_HANDLER.matcher("img.onerror = () => {};").find());
        assertFalse(INLINE_HANDLER.matcher("<div class=\"collage-img\">").find());
        assertFalse(SRC_ATTR.matcher(" type=\"module\"").find());
    }

    // --- Served over HTTP ---

    @Test
    void loginPageIsServedWithThePolicyAndExternalScript() throws Exception {
        HttpResponse<String> resp = get("/login.html");
        assertEquals(200, resp.statusCode());
        assertEquals(ResponseWriter.CONTENT_SECURITY_POLICY,
            resp.headers().firstValue("Content-Security-Policy").orElse(null));
        assertTrue(resp.body().contains("<script src=\"/login.js\"></script>"));
    }

    @Test
    void loginScriptIsPublicAndServedAsJavaScript() throws Exception {
        HttpResponse<String> resp = get("/login.js");
        assertEquals(200, resp.statusCode(), "login.js must load before the user has a token");
        assertTrue(resp.headers().firstValue("Content-Type").orElse("").startsWith("application/javascript"));
        assertTrue(resp.body().contains("/auth/login"));
    }

    @Test
    void indexPageCarriesThePolicy() throws Exception {
        HttpResponse<String> resp = get("/");
        assertEquals(200, resp.statusCode());
        assertEquals(ResponseWriter.CONTENT_SECURITY_POLICY,
            resp.headers().firstValue("Content-Security-Policy").orElse(null));
    }
}
