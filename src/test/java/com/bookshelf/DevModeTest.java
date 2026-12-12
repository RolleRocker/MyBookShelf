package com.bookshelf;

import com.bookshelf.adapter.out.auth.Pbkdf2PasswordHasher;
import com.bookshelf.domain.service.BookService;
import static org.junit.jupiter.api.Assertions.*;

import com.bookshelf.adapter.in.http.AuthController;
import com.bookshelf.adapter.in.http.BookController;
import com.bookshelf.adapter.in.http.BookCsvController;
import com.bookshelf.adapter.in.http.BookStatsController;
import com.bookshelf.adapter.in.http.GoalController;
import com.bookshelf.adapter.in.http.ShelfController;
import com.bookshelf.adapter.in.mcp.McpController;
import com.bookshelf.adapter.out.auth.JwtUtil;
import com.bookshelf.adapter.out.persistence.InMemoryBookRepository;
import com.bookshelf.adapter.out.persistence.InMemoryGoalRepository;
import com.bookshelf.adapter.out.persistence.InMemoryShelfRepository;
import com.bookshelf.adapter.out.persistence.InMemoryUserRepository;
import com.bookshelf.framework.http.HttpServer;
import com.bookshelf.framework.http.LocalOnlyGuard;
import com.bookshelf.framework.http.Router;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.net.InetAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Local dev mode (AUTH_DISABLED=true): no login required, and by default the server
 * listens on loopback only so it can't be reached from the network by accident.
 */
public class DevModeTest {

    private static HttpServer server;
    private static HttpClient client;
    private static int port;

    @BeforeAll
    static void startDevServer() throws Exception {
        InMemoryBookRepository books = new InMemoryBookRepository();
        InMemoryShelfRepository shelves = new InMemoryShelfRepository(books);
        AuthController authController = new AuthController(
            new InMemoryUserRepository(), new JwtUtil("test-secret"), new Pbkdf2PasswordHasher(), null, null, false, false);
        Router router = App.createRouter(
            new BookController(books, new BookService(books, null), shelves),
            new BookStatsController(books),
            new BookCsvController(books, new BookService(books, null)),
            new ShelfController(shelves, books),
            new McpController(books, shelves),
            new GoalController(new InMemoryGoalRepository(), books),
            authController);
        // Wired the way App.main does it when AUTH_DISABLED=true and BIND_ADDRESS is unset
        server = new HttpServer(0, router, null, App.resolveBindAddress(true, null), new LocalOnlyGuard());
        server.start();
        port = server.getPort();
        client = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();
        for (int i = 0; i < 50; i++) {
            try (java.net.Socket s = new java.net.Socket(InetAddress.getLoopbackAddress(), port)) {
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

    private HttpResponse<String> send(String method, String path, String body) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder()
            .uri(URI.create("http://127.0.0.1:" + port + path))
            .header("Content-Type", "application/json");
        b.method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body));
        return client.send(b.build(), HttpResponse.BodyHandlers.ofString());
    }

    // --- Bind address resolution ---

    @Test
    void devModeDefaultsToLoopbackOnly() throws Exception {
        assertTrue(App.resolveBindAddress(true, null).isLoopbackAddress());
        assertTrue(App.resolveBindAddress(true, "").isLoopbackAddress());
        assertTrue(App.resolveBindAddress(true, "   ").isLoopbackAddress());
    }

    @Test
    void explicitBindAddressWins() throws Exception {
        assertTrue(App.resolveBindAddress(true, "0.0.0.0").isAnyLocalAddress());
        assertTrue(App.resolveBindAddress(false, "127.0.0.1").isLoopbackAddress());
    }

    @Test
    void normalModeListensOnAllInterfacesByDefault() throws Exception {
        assertNull(App.resolveBindAddress(false, null));
    }

    @Test
    void devServerIsActuallyBoundToLoopback() {
        assertTrue(server.getBindAddress().isLoopbackAddress());
    }

    // --- No login required ---

    @Test
    void crudWorksWithoutToken() throws Exception {
        HttpResponse<String> created = send("POST", "/books",
            "{\"title\":\"Dune\",\"author\":\"Frank Herbert\",\"readStatus\":\"READING\"}");
        assertEquals(201, created.statusCode());
        String id = JsonParser.parseString(created.body()).getAsJsonObject().get("id").getAsString();

        assertEquals(200, send("GET", "/books", null).statusCode());
        assertEquals(200, send("PUT", "/books/" + id, "{\"readStatus\":\"FINISHED\"}").statusCode());
        assertEquals(204, send("DELETE", "/books/" + id, null).statusCode());
    }

    @Test
    void shelvesGoalsStatsAndExportWorkWithoutToken() throws Exception {
        assertEquals(200, send("GET", "/shelves", null).statusCode());
        assertEquals(200, send("GET", "/goals", null).statusCode());
        assertEquals(200, send("GET", "/books/stats", null).statusCode());
        assertEquals(200, send("GET", "/books/export", null).statusCode());
    }

    @Test
    void mcpWorksWithoutToken() throws Exception {
        HttpResponse<String> resp = send("POST", "/mcp",
            "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/list\",\"params\":{}}");
        assertEquals(200, resp.statusCode());
        assertTrue(resp.body().contains("list_books"));
    }

    @Test
    void garbageTokenIsIgnoredRatherThanRejected() throws Exception {
        // The frontend may still hold an old token from normal mode
        HttpResponse<String> resp = client.send(HttpRequest.newBuilder()
            .uri(URI.create("http://127.0.0.1:" + port + "/books"))
            .header("Authorization", "Bearer stale-token")
            .GET().build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(200, resp.statusCode());
    }

    // --- Frontend signal ---

    @Test
    void authConfigTellsFrontendLoginIsNotRequired() throws Exception {
        HttpResponse<String> resp = send("GET", "/auth/config", null);
        assertEquals(200, resp.statusCode());
        JsonObject config = JsonParser.parseString(resp.body()).getAsJsonObject();
        assertFalse(config.get("authRequired").getAsBoolean());
    }

    @Test
    void authIsRequiredByDefault() {
        AuthController normal = new AuthController(new InMemoryUserRepository(), new JwtUtil("test-secret"), new Pbkdf2PasswordHasher());
        String body = normal.handleGetAuthConfig(
            new com.bookshelf.framework.http.HttpRequest("GET", "/auth/config",
                new java.util.HashMap<>(), new java.util.HashMap<>(), null)).getBody();
        assertTrue(JsonParser.parseString(body).getAsJsonObject().get("authRequired").getAsBoolean());
    }

    // --- Browser attacks on the unauthenticated server (raw sockets: HttpClient won't forge Host) ---

    /** Sends a raw HTTP/1.1 request and returns the status code. */
    private int rawRequest(String method, String path, String host, String origin, String contentType, String body)
            throws IOException {
        byte[] bodyBytes = body == null ? new byte[0] : body.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        final String crlf = "\r\n";
        StringBuilder req = new StringBuilder()
            .append(method).append(' ').append(path).append(" HTTP/1.1").append(crlf)
            .append("Host: ").append(host).append(crlf);
        if (origin != null) req.append("Origin: ").append(origin).append(crlf);
        if (contentType != null) req.append("Content-Type: ").append(contentType).append(crlf);
        req.append("Content-Length: ").append(bodyBytes.length).append(crlf).append(crlf);
        try (java.net.Socket socket = new java.net.Socket(InetAddress.getLoopbackAddress(), port)) {
            socket.setSoTimeout(5000);
            var out = socket.getOutputStream();
            out.write(req.toString().getBytes(java.nio.charset.StandardCharsets.US_ASCII));
            out.write(bodyBytes);
            out.flush();
            String statusLine = new java.io.BufferedReader(new java.io.InputStreamReader(socket.getInputStream(),
                java.nio.charset.StandardCharsets.US_ASCII)).readLine();
            return Integer.parseInt(statusLine.split(" ")[1]);
        }
    }

    private String local() {
        return "localhost:" + port;
    }

    @Test
    void dnsRebindingHostIsRejected() throws Exception {
        assertEquals(403, rawRequest("GET", "/books", "attacker.example:" + port, null, null, null));
        assertEquals(403, rawRequest("POST", "/mcp", "attacker.example", null, "application/json",
            "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/list\",\"params\":{}}"));
        assertEquals(403, rawRequest("GET", "/", "localhost.attacker.example", null, null, null));
    }

    @Test
    void crossSiteSimplePostIsRejectedAndCreatesNothing() throws Exception {
        int before = JsonParser.parseString(send("GET", "/books", null).body()).getAsJsonArray().size();

        // What a malicious page can send with <form> / fetch(no-cors): text/plain, no preflight
        int status = rawRequest("POST", "/books", local(), "https://evil.example", "text/plain",
            "{\"title\":\"Injected\",\"author\":\"Attacker\",\"readStatus\":\"READING\"}");

        assertEquals(403, status);
        int after = JsonParser.parseString(send("GET", "/books", null).body()).getAsJsonArray().size();
        assertEquals(before, after, "no book may be created");
    }

    @Test
    void crossSiteDeleteAndImportAreRejected() throws Exception {
        assertEquals(403, rawRequest("DELETE", "/books/" + java.util.UUID.randomUUID(), local(),
            "http://evil.example", null, null));
        assertEquals(403, rawRequest("POST", "/books/import", local(), "null", "text/csv", "title,author\nX,Y\n"));
    }

    @Test
    void otherLocalhostPortIsADifferentOrigin() throws Exception {
        assertEquals(403, rawRequest("POST", "/books", local(), "http://localhost:3000", "application/json",
            "{\"title\":\"X\",\"author\":\"Y\",\"readStatus\":\"READING\"}"));
    }

    @Test
    void sameOriginBrowserRequestsAreAllowed() throws Exception {
        assertEquals(201, rawRequest("POST", "/books", local(), "http://" + local(), "application/json",
            "{\"title\":\"Mine\",\"author\":\"Me\",\"readStatus\":\"READING\"}"));
        assertEquals(200, rawRequest("GET", "/books", "127.0.0.1:" + port, "http://127.0.0.1:" + port, null, null));
    }

    @Test
    void nonBrowserClientsWithoutOriginAreAllowed() throws Exception {
        // curl, Claude Code's MCP client
        assertEquals(200, rawRequest("POST", "/mcp", local(), null, "application/json",
            "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/list\",\"params\":{}}"));
        assertEquals(200, rawRequest("GET", "/health", "[::1]:" + port, null, null, null));
    }
}
