package com.bookshelf;

import static org.junit.jupiter.api.Assertions.*;

import com.bookshelf.adapter.in.http.AuthController;
import com.bookshelf.adapter.in.http.BookController;
import com.bookshelf.adapter.in.http.BookCsvController;
import com.bookshelf.adapter.in.http.BookStatsController;
import com.bookshelf.adapter.in.http.GoalController;
import com.bookshelf.adapter.in.http.SeriesController;
import com.bookshelf.adapter.in.http.ShelfController;
import com.bookshelf.adapter.in.mcp.McpController;
import com.bookshelf.adapter.out.auth.JwtUtil;
import com.bookshelf.adapter.out.auth.Pbkdf2PasswordHasher;
import com.bookshelf.adapter.out.persistence.InMemoryBookRepository;
import com.bookshelf.adapter.out.persistence.InMemoryGoalRepository;
import com.bookshelf.adapter.out.persistence.InMemorySeriesRepository;
import com.bookshelf.adapter.out.persistence.InMemoryShelfRepository;
import com.bookshelf.adapter.out.persistence.InMemoryUserRepository;
import com.bookshelf.domain.service.BookService;
import com.bookshelf.domain.service.SeriesService;
import com.bookshelf.framework.http.HttpServer;
import com.bookshelf.framework.http.Router;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.*;

public class SeriesApiTest {

    private static HttpServer server;
    private static HttpClient client;
    private static InMemoryBookRepository repository;
    private static InMemorySeriesRepository seriesRepository;
    private static int port;
    private static String authToken;

    @BeforeAll
    static void startServer() throws Exception {
        repository = new InMemoryBookRepository();
        seriesRepository = new InMemorySeriesRepository();
        InMemoryShelfRepository shelfRepository = new InMemoryShelfRepository(repository);
        BookService bookService = new BookService(repository, null);
        JwtUtil jwtUtil = new JwtUtil("test-secret");
        AuthController authController = new AuthController(
            new InMemoryUserRepository(), jwtUtil, new Pbkdf2PasswordHasher());
        Router router = App.createRouter(
            new BookController(repository, bookService, shelfRepository),
            new BookStatsController(repository),
            new BookCsvController(repository, bookService),
            new ShelfController(shelfRepository, repository),
            new McpController(repository, shelfRepository),
            new GoalController(new InMemoryGoalRepository(), repository),
            authController);
        App.addSeriesRoutes(router, new SeriesController(new SeriesService(repository, seriesRepository)));
        server = new HttpServer(0, router, App.createAuthMiddleware(jwtUtil, null));
        server.start();
        port = server.getPort();
        client = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();
        for (int i = 0; i < 50; i++) {
            try (var s = new java.net.Socket("localhost", port)) { break; } catch (java.io.IOException e) { Thread.sleep(50); }
        }
        var reg = send("POST", "/auth/register", "{\"username\":\"testuser\",\"password\":\"testpassword123\"}", false);
        authToken = JsonParser.parseString(reg.body()).getAsJsonObject().get("token").getAsString();
    }

    @AfterAll
    static void stopServer() {
        if (server != null) server.stop();
    }

    @BeforeEach
    void clean() {
        repository.clear();
        seriesRepository.findAll().forEach(s -> seriesRepository.delete(s.getName()));
    }

    private static HttpResponse<String> send(String method, String path, String body, boolean auth) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder().uri(URI.create("http://localhost:" + port + path))
            .header("Content-Type", "application/json");
        if (auth) b.header("Authorization", "Bearer " + authToken);
        b.method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body));
        return client.send(b.build(), HttpResponse.BodyHandlers.ofString());
    }

    private static HttpResponse<String> call(String method, String path, String body) throws Exception {
        return send(method, path, body, true);
    }

    private static String enc(String s) {
        return URLEncoder.encode(s, StandardCharsets.UTF_8);
    }

    private void book(String title, String series, Double number, String status) throws Exception {
        JsonObject j = new JsonObject();
        j.addProperty("title", title);
        j.addProperty("author", "A");
        j.addProperty("series", series);
        if (number != null) j.addProperty("seriesNumber", number);
        j.addProperty("readStatus", status);
        assertEquals(201, call("POST", "/books", j.toString()).statusCode());
    }

    private static JsonObject obj(HttpResponse<String> r) {
        return JsonParser.parseString(r.body()).getAsJsonObject();
    }

    @Test
    void listReturnsOverview() throws Exception {
        book("Unsouled", "Cradle", 1.0, "FINISHED");
        book("Soulsmith", "Cradle", 2.0, "READING");
        book("Solo", "Other", 1.0, "FINISHED");
        var res = call("GET", "/series", null);
        assertEquals(200, res.statusCode());
        JsonArray arr = JsonParser.parseString(res.body()).getAsJsonArray();
        assertEquals(2, arr.size());
        JsonObject cradle = arr.get(0).getAsJsonObject();
        assertEquals("Cradle", cradle.get("name").getAsString());
        assertEquals(2, cradle.get("books").getAsJsonArray().size());
        assertTrue(cradle.get("notes").isJsonNull());
        assertTrue(cradle.get("checkedAt").isJsonNull());
    }

    @Test
    void activeFilter() throws Exception {
        book("Unsouled", "Cradle", 1.0, "READING");
        book("Solo", "Done", 1.0, "FINISHED");
        JsonArray arr = JsonParser.parseString(call("GET", "/series?status=active", null).body()).getAsJsonArray();
        assertEquals(1, arr.size());
        assertEquals("Cradle", arr.get(0).getAsJsonObject().get("name").getAsString());
    }

    @Test
    void getOneByName() throws Exception {
        book("Unsouled", "Cradle", 1.0, "FINISHED");
        var res = call("GET", "/series?name=cradle", null);
        assertEquals(200, res.statusCode());
        assertEquals("Cradle", obj(res).get("name").getAsString());
    }

    @Test
    void getUnknownIs404() throws Exception {
        var res = call("GET", "/series?name=Nope", null);
        assertEquals(404, res.statusCode());
        assertEquals("Series not found", obj(res).get("error").getAsString());
    }

    @Test
    void putUpdatesFieldsAndRenames() throws Exception {
        book("Unsouled", "Cradle", 1.0, "FINISHED");
        var res = call("PUT", "/series?name=Cradle",
            "{\"latestReleased\":\"Book 12\",\"checkedAt\":\"2026-12-01\",\"notes\":\"n\"}");
        assertEquals(200, res.statusCode());
        assertEquals("Book 12", obj(res).get("latestReleased").getAsString());
        assertEquals("2026-12-01", obj(res).get("checkedAt").getAsString());

        // Omitted keys stay, explicit null clears.
        res = call("PUT", "/series?name=Cradle", "{\"notes\":null}");
        assertEquals(200, res.statusCode());
        assertTrue(obj(res).get("notes").isJsonNull());
        assertEquals("Book 12", obj(res).get("latestReleased").getAsString());

        res = call("PUT", "/series?name=Cradle", "{\"name\":\"Cradle Saga\"}");
        assertEquals(200, res.statusCode());
        assertEquals("Cradle Saga", obj(res).get("name").getAsString());
        assertEquals("Book 12", obj(res).get("latestReleased").getAsString());
        assertEquals(404, call("GET", "/series?name=Cradle", null).statusCode());
    }

    @Test
    void renameOntoExistingSeriesViaHttpKeepsTargetFields() throws Exception {
        book("Unsouled", "Old", 1.0, "FINISHED");
        book("Soulsmith", "New", 1.0, "FINISHED");
        assertEquals(200, call("PUT", "/series?name=New",
            "{\"latestReleased\":\"target latest\",\"notes\":\"target notes\"}").statusCode());
        var res = call("PUT", "/series?name=Old",
            "{\"name\":\"New\",\"latestReleased\":\"req\",\"notes\":null,\"upcoming\":\"req up\",\"checkedAt\":\"2026-12-15\"}");
        assertEquals(200, res.statusCode());
        assertEquals("target latest", obj(res).get("latestReleased").getAsString());
        assertEquals("target notes", obj(res).get("notes").getAsString());
        assertEquals("req up", obj(res).get("upcoming").getAsString());
    }

    @Test
    void putValidationIs400() throws Exception {
        book("Unsouled", "Cradle", 1.0, "FINISHED");
        assertEquals(400, call("PUT", "/series?name=Cradle", "{\"checkedAt\":\"yesterday\"}").statusCode());
        assertEquals(400, call("PUT", "/series?name=Cradle", "{\"notes\":5}").statusCode());
        assertEquals(400, call("PUT", "/series?name=Cradle", "{\"name\":\"  \"}").statusCode());
        assertEquals(400, call("PUT", "/series?name=Cradle", "not json").statusCode());
        var res = call("PUT", "/series", "{}");
        assertEquals(400, res.statusCode());
        assertEquals("name is required", obj(res).get("error").getAsString());
    }

    @Test
    void putUnknownIs404() throws Exception {
        var res = call("PUT", "/series?name=Nope", "{\"notes\":\"x\"}");
        assertEquals(404, res.statusCode());
        assertEquals("Series not found", obj(res).get("error").getAsString());
    }

    @Test
    void seriesNameWithSlashAndAmpersandRoundTrips() throws Exception {
        String name = "Ascend Online [publication order] & 1/2 %";
        book("Book", name, 1.0, "READING");
        var res = call("GET", "/series?name=" + enc(name), null);
        assertEquals(200, res.statusCode());
        assertEquals(name, obj(res).get("name").getAsString());

        res = call("PUT", "/series?name=" + enc(name), "{\"notes\":\"ok\"}");
        assertEquals(200, res.statusCode());
        assertEquals("ok", obj(res).get("notes").getAsString());
        assertEquals(name, obj(res).get("name").getAsString());
    }

    @Test
    void requiresAuth() throws Exception {
        assertEquals(401, send("GET", "/series", null, false).statusCode());
        assertEquals(401, send("GET", "/series?name=x", null, false).statusCode());
        assertEquals(401, send("PUT", "/series?name=x", "{}", false).statusCode());
    }
}
