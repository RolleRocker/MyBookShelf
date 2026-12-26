package com.bookshelf;

import static org.junit.jupiter.api.Assertions.*;

import com.bookshelf.adapter.in.http.AuthController;
import com.bookshelf.adapter.in.http.BookController;
import com.bookshelf.adapter.in.http.BookCsvController;
import com.bookshelf.adapter.in.http.BookStatsController;
import com.bookshelf.adapter.in.http.GoalController;
import com.bookshelf.adapter.in.http.SeriesBookController;
import com.bookshelf.adapter.in.http.SeriesController;
import com.bookshelf.adapter.in.http.ShelfController;
import com.bookshelf.adapter.in.mcp.McpController;
import com.bookshelf.adapter.out.auth.JwtUtil;
import com.bookshelf.adapter.out.auth.Pbkdf2PasswordHasher;
import com.bookshelf.adapter.out.persistence.InMemoryBookRepository;
import com.bookshelf.adapter.out.persistence.InMemoryGoalRepository;
import com.bookshelf.adapter.out.persistence.InMemorySeriesBookRepository;
import com.bookshelf.adapter.out.persistence.InMemorySeriesRepository;
import com.bookshelf.adapter.out.persistence.InMemoryShelfRepository;
import com.bookshelf.adapter.out.persistence.InMemoryUserRepository;
import com.bookshelf.domain.service.BookService;
import com.bookshelf.domain.service.SeriesBookService;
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
import java.time.Clock;
import java.util.UUID;
import org.junit.jupiter.api.*;

public class SuggestionsApiTest {

    private static HttpServer server;
    private static HttpClient client;
    private static InMemoryBookRepository repository;
    private static InMemorySeriesRepository seriesRepository;
    private static InMemorySeriesBookRepository seriesBookRepository;
    private static int port;
    private static String authToken;

    @BeforeAll
    static void startServer() throws Exception {
        repository = new InMemoryBookRepository();
        seriesRepository = new InMemorySeriesRepository();
        seriesBookRepository = new InMemorySeriesBookRepository();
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
        SeriesService seriesService = new SeriesService(repository, seriesRepository, seriesBookRepository);
        App.addSeriesRoutes(router, new SeriesController(seriesService));
        App.addSeriesBookRoutes(router, new SeriesBookController(new SeriesBookService(
            repository, seriesBookRepository, seriesService,
            new com.bookshelf.domain.port.out.SeriesBookCoverLoader() {
                @Override public boolean accepts(String url) { return url.startsWith("https://m.media-amazon.com/"); }
                @Override public void loadCoverAsync(UUID id, String url) { }
            }, Clock.systemDefaultZone())));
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
        seriesBookRepository.findAll().forEach(b -> seriesBookRepository.delete(b.getId()));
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

    private void book(String title, String series, double number) throws Exception {
        JsonObject j = new JsonObject();
        j.addProperty("title", title);
        j.addProperty("author", "A");
        j.addProperty("series", series);
        j.addProperty("seriesNumber", number);
        j.addProperty("readStatus", "FINISHED");
        assertEquals(201, call("POST", "/books", j.toString()).statusCode());
    }

    private HttpResponse<String> put(String series, String json) throws Exception {
        return call("PUT", "/series/books?name=" + enc(series), json);
    }

    private static JsonArray arr(HttpResponse<String> r) {
        return JsonParser.parseString(r.body()).getAsJsonArray();
    }

    @Test
    void groupCarriesLatestPurchaseDateOfOwnedBooks() throws Exception {
        for (String[] b : new String[][]{{"1", "2019-03-01"}, {"2", "2023-07-15"}, {"3", null}}) {
            JsonObject j = new JsonObject();
            j.addProperty("title", "Cradle " + b[0]);
            j.addProperty("author", "A");
            j.addProperty("series", "Cradle");
            j.addProperty("seriesNumber", Integer.parseInt(b[0]));
            j.addProperty("readStatus", "FINISHED");
            if (b[1] != null) j.addProperty("purchasedAt", b[1]);
            assertEquals(201, call("POST", "/books", j.toString()).statusCode());
        }
        book("Book of Ash 1", "Ash", 1);
        put("Cradle", "{\"number\":4,\"title\":\"Four\"}");
        put("Ash", "{\"number\":2,\"title\":\"Two\"}");
        JsonArray groups = arr(call("GET", "/suggestions", null));
        for (var g : groups) {
            JsonObject o = g.getAsJsonObject();
            if (o.get("series").getAsString().equals("Cradle")) assertEquals("2023-07-15", o.get("lastPurchasedAt").getAsString());
            else assertTrue(o.get("lastPurchasedAt").isJsonNull());
        }
    }

    @Test
    void putThenGetSuggestions() throws Exception {
        book("Unsouled", "Cradle", 1);
        var res = put("Cradle", "{\"number\":2,\"title\":\"Soulsmith\",\"releaseDate\":\"2000-01-01\"}");
        assertEquals(200, res.statusCode());
        assertEquals("Soulsmith", JsonParser.parseString(res.body()).getAsJsonObject().get("title").getAsString());
        JsonArray groups = arr(call("GET", "/suggestions", null));
        assertEquals(1, groups.size());
        assertEquals("Cradle", groups.get(0).getAsJsonObject().get("series").getAsString());
        assertEquals(1, groups.get(0).getAsJsonObject().get("books").getAsJsonArray().size());
    }

    @Test
    void getSeriesBooksMarksOwned() throws Exception {
        book("Unsouled", "Cradle", 1);
        put("Cradle", "{\"number\":1,\"title\":\"Unsouled\"}");
        put("Cradle", "{\"number\":2,\"title\":\"Soulsmith\"}");
        JsonArray list = arr(call("GET", "/series/books?name=Cradle", null));
        assertEquals(2, list.size());
        assertTrue(list.get(0).getAsJsonObject().get("owned").getAsBoolean());
        assertFalse(list.get(1).getAsJsonObject().get("owned").getAsBoolean());
    }

    @Test
    void statusFilter() throws Exception {
        book("Unsouled", "Cradle", 1);
        put("Cradle", "{\"number\":2,\"title\":\"Out\",\"releaseDate\":\"2000-01-01\"}");
        put("Cradle", "{\"number\":3,\"title\":\"Soon\",\"releaseDate\":\"2999-01-01\"}");
        var out = arr(call("GET", "/suggestions?status=out", null)).get(0).getAsJsonObject().get("books").getAsJsonArray();
        assertEquals(1, out.size());
        assertEquals("Out", out.get(0).getAsJsonObject().get("title").getAsString());
        var up = arr(call("GET", "/suggestions?status=upcoming", null)).get(0).getAsJsonObject().get("books").getAsJsonArray();
        assertEquals("Soon", up.get(0).getAsJsonObject().get("title").getAsString());
    }

    @Test
    void invalidStatusIs400() throws Exception {
        assertEquals(400, call("GET", "/suggestions?status=bogus", null).statusCode());
    }

    @Test
    void seriesNameWithSpecialCharactersRoundTrips() throws Exception {
        String name = "Rock/Paper & 100% 'Scissors'";
        book("One", name, 1);
        assertEquals(200, put(name, "{\"number\":2,\"title\":\"Two\"}").statusCode());
        JsonArray list = arr(call("GET", "/series/books?name=" + enc(name), null));
        assertEquals(1, list.size());
        assertEquals(name, list.get(0).getAsJsonObject().get("series").getAsString());
    }

    @Test
    void validationIs400AndUnknownSeriesIs404() throws Exception {
        book("Unsouled", "Cradle", 1);
        assertEquals(400, put("Cradle", "{\"title\":\"no number\"}").statusCode());
        assertEquals(400, put("Cradle", "{\"number\":2,\"url\":\"http://x.test\"}").statusCode());
        assertEquals(400, put("Cradle", "{\"number\":2,\"coverUrl\":\"https://evil.test/c.jpg\"}").statusCode());
        assertEquals(400, put("Cradle", "{\"number\":2,\"coverUrl\":\"http://m.media-amazon.com/c.jpg\"}").statusCode());
        assertEquals(200, put("Cradle", "{\"number\":2,\"coverUrl\":\"https://m.media-amazon.com/c.jpg\"}").statusCode());
        assertEquals(400, put("Cradle", "not json").statusCode());
        assertEquals(400, call("PUT", "/series/books", "{\"number\":2}").statusCode());
        assertEquals(404, put("Nope", "{\"number\":2}").statusCode());
        assertEquals(404, call("GET", "/series/books?name=Nope", null).statusCode());
        assertEquals(400, call("GET", "/series/books", null).statusCode());
    }

    @Test
    void deleteRemovesAndUnknownIs404() throws Exception {
        book("Unsouled", "Cradle", 1);
        String id = JsonParser.parseString(put("Cradle", "{\"number\":2}").body()).getAsJsonObject().get("id").getAsString();
        var del = call("DELETE", "/series-books/" + id, null);
        assertEquals(204, del.statusCode());
        assertEquals(0, arr(call("GET", "/series/books?name=Cradle", null)).size());
        assertEquals(404, call("DELETE", "/series-books/" + id, null).statusCode());
        assertEquals(404, call("DELETE", "/series-books/not-a-uuid", null).statusCode());
    }

    @Test
    void routesRequireAuth() throws Exception {
        assertEquals(401, send("GET", "/suggestions", null, false).statusCode());
        assertEquals(401, send("GET", "/series/books?name=x", null, false).statusCode());
        assertEquals(404, send("GET", "/series-books/" + UUID.randomUUID() + "/cover", null, false).statusCode());
    }

    @Test
    void knownBooksNeverAppearInBooksStatsOrCsv() throws Exception {
        book("Unsouled", "Cradle", 1);
        String[] paths = {"/books", "/books/stats", "/books/export"};
        String[] before = new String[paths.length];
        for (int i = 0; i < paths.length; i++) before[i] = call("GET", paths[i], null).body();
        put("Cradle", "{\"number\":2,\"title\":\"Soulsmith\"}");
        put("Cradle", "{\"number\":3,\"title\":\"Blackflame\"}");
        for (int i = 0; i < paths.length; i++) assertEquals(before[i], call("GET", paths[i], null).body(), paths[i]);
    }

    @Test
    void unchangedCoverIsNotSentAgainButAReplacedOneIs() throws Exception {
        book("Unsouled", "Cradle", 1);
        put("Cradle", "{\"number\":2,\"title\":\"Soulsmith\"}");
        UUID id = seriesBookRepository.findAll().get(0).getId();
        seriesBookRepository.saveCover(id, new byte[] {1, 2, 3});
        String path = "/series-books/" + id + "/cover";
        HttpResponse<byte[]> first = getCover(path, null);
        assertEquals(200, first.statusCode());
        assertArrayEquals(new byte[] {1, 2, 3}, first.body());
        assertEquals("no-cache", first.headers().firstValue("Cache-Control").orElse(null));
        String etag = first.headers().firstValue("ETag").orElseThrow();

        HttpResponse<byte[]> unchanged = getCover(path, etag);
        assertEquals(304, unchanged.statusCode());
        assertEquals(0, unchanged.body().length);
        assertEquals(etag, unchanged.headers().firstValue("ETag").orElse(null));
        assertEquals("no-cache", unchanged.headers().firstValue("Cache-Control").orElse(null));
        assertTrue(unchanged.headers().firstValue("Content-Length").isEmpty());

        seriesBookRepository.saveCover(id, new byte[] {4, 5, 6});
        HttpResponse<byte[]> replaced = getCover(path, etag);
        assertEquals(200, replaced.statusCode());
        assertArrayEquals(new byte[] {4, 5, 6}, replaced.body());
        assertNotEquals(etag, replaced.headers().firstValue("ETag").orElse(null));
    }

    private static HttpResponse<byte[]> getCover(String path, String ifNoneMatch) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder().uri(URI.create("http://localhost:" + port + path));
        if (ifNoneMatch != null) b.header("If-None-Match", ifNoneMatch);
        return client.send(b.build(), HttpResponse.BodyHandlers.ofByteArray());
    }
}
