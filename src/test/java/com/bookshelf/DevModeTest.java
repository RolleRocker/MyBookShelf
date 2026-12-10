package com.bookshelf;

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
            new InMemoryUserRepository(), new JwtUtil("test-secret"), null, null, false, false);
        Router router = App.createRouter(
            new BookController(books, null, shelves),
            new BookStatsController(books),
            new BookCsvController(books, null),
            new ShelfController(shelves, books),
            new McpController(books, shelves),
            new GoalController(new InMemoryGoalRepository(), books),
            authController);
        // Wired the way App.main does it when AUTH_DISABLED=true and BIND_ADDRESS is unset
        server = new HttpServer(0, router, null, App.resolveBindAddress(true, null));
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
        AuthController normal = new AuthController(new InMemoryUserRepository(), new JwtUtil("test-secret"));
        String body = normal.handleGetAuthConfig(
            new com.bookshelf.framework.http.HttpRequest("GET", "/auth/config",
                new java.util.HashMap<>(), new java.util.HashMap<>(), null)).getBody();
        assertTrue(JsonParser.parseString(body).getAsJsonObject().get("authRequired").getAsBoolean());
    }
}
