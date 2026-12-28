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
import com.bookshelf.adapter.out.persistence.InMemorySeriesRepository;
import com.bookshelf.domain.service.SeriesService;
import com.bookshelf.domain.service.SeriesBookService;
import com.bookshelf.adapter.out.persistence.InMemorySeriesBookRepository;
import com.bookshelf.adapter.out.persistence.InMemoryUserRepository;
import com.bookshelf.framework.http.AuthMiddleware;
import com.bookshelf.framework.http.HttpServer;
import com.bookshelf.framework.http.Router;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import org.junit.jupiter.api.*;

@TestMethodOrder(MethodOrderer.MethodName.class)
public class McpTest {

    private static HttpServer server;
    private static HttpClient client;
    private static InMemoryBookRepository repository;
    private static InMemoryShelfRepository shelfRepository;
    private static InMemorySeriesRepository seriesRepository;
    private static final InMemoryGoalRepository goalRepository = new InMemoryGoalRepository();
    private static int port;
    private static String authToken;

    @BeforeAll
    static void startServer() throws IOException, InterruptedException {
        repository = new InMemoryBookRepository();
        shelfRepository = new InMemoryShelfRepository(repository);
        BookController controller = new BookController(repository, new BookService(repository, null), shelfRepository);
        ShelfController shelfController = new ShelfController(shelfRepository, repository);
        seriesRepository = new InMemorySeriesRepository();
        InMemorySeriesBookRepository seriesBookRepository = new InMemorySeriesBookRepository();
        SeriesService seriesService = new SeriesService(repository, seriesRepository, seriesBookRepository);
        SeriesBookService seriesBookService = new SeriesBookService(repository, seriesBookRepository, seriesService,
                new com.bookshelf.domain.port.out.SeriesBookCoverLoader() {
                    @Override public boolean accepts(String url) { return true; }
                    @Override public void loadCoverAsync(java.util.UUID id, String url) { }
                }, java.time.Clock.systemDefaultZone());
        McpController mcpController = new McpController(repository, shelfRepository, seriesService, seriesBookService,
                new BookService(repository, null), new com.bookshelf.domain.service.ShelfService(shelfRepository),
                new com.bookshelf.domain.service.GoalService(goalRepository, repository, java.time.Clock.systemDefaultZone()));
        GoalController goalController = new GoalController(goalRepository, repository);
        JwtUtil jwtUtil = new JwtUtil("test-secret");
        InMemoryUserRepository userRepository = new InMemoryUserRepository();
        AuthController authController = new AuthController(userRepository, jwtUtil, new Pbkdf2PasswordHasher());
        AuthMiddleware authMiddleware = App.createAuthMiddleware(jwtUtil, null);
        BookStatsController statsController = new BookStatsController(repository);
        BookCsvController csvController = new BookCsvController(repository, new BookService(repository, null));
        Router router = App.createRouter(controller, statsController, csvController, shelfController, mcpController, goalController, authController);
        server = new HttpServer(0, router, authMiddleware);
        server.start();
        port = server.getPort();
        client = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();
        waitForServer(port);
        // Register test user and get auth token
        String regBody = "{\"username\":\"testuser\",\"password\":\"testpassword123\"}";
        var regResp = client.send(
            HttpRequest.newBuilder()
                .uri(URI.create("http://localhost:" + port + "/auth/register"))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(regBody))
                .build(),
            HttpResponse.BodyHandlers.ofString());
        authToken = JsonParser.parseString(regResp.body()).getAsJsonObject().get("token").getAsString();
    }

    @AfterAll
    static void stopServer() {
        if (server != null) server.stop();
    }

    private static void waitForServer(int port) throws InterruptedException {
        for (int i = 0; i < 50; i++) {
            try (java.net.Socket s = new java.net.Socket("localhost", port)) {
                return;
            } catch (java.io.IOException e) {
                Thread.sleep(50);
            }
        }
        throw new RuntimeException("Server did not start within 2.5s on port " + port);
    }

    @BeforeEach
    void cleanRepository() {
        repository.clear();
        shelfRepository.clear();
        goalRepository.clear();
    }

    // --- Helper methods ---

    private HttpResponse<String> mcpPost(String jsonBody) throws Exception {
        return mcpPostWithAuthHeader(jsonBody, "Bearer " + authToken);
    }

    /** POST /mcp with an explicit Authorization header value, or none if null. */
    private HttpResponse<String> mcpPostWithAuthHeader(String jsonBody, String authHeader) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder()
                .uri(URI.create("http://localhost:" + port + "/mcp"))
                .header("Content-Type", "application/json")
                .header("Accept", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(jsonBody));
        if (authHeader != null) builder.header("Authorization", authHeader);
        return client.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }

    private String jsonRpc(int id, String method, String paramsJson) {
        return "{\"jsonrpc\":\"2.0\",\"id\":" + id + ",\"method\":\"" + method + "\",\"params\":" + paramsJson + "}";
    }

    private String toolCall(int id, String toolName, String argsJson) {
        return jsonRpc(id, "tools/call", "{\"name\":\"" + toolName + "\",\"arguments\":" + argsJson + "}");
    }

    private String getToolResultText(HttpResponse<String> response) {
        JsonObject json = JsonParser.parseString(response.body()).getAsJsonObject();
        return json.getAsJsonObject("result")
                .getAsJsonArray("content")
                .get(0).getAsJsonObject()
                .get("text").getAsString();
    }

    private void addBook(String title, String author, String readStatus, int rating) throws Exception {
        JsonObject book = new JsonObject();
        book.addProperty("title", title);
        book.addProperty("author", author);
        book.addProperty("readStatus", readStatus);
        if (rating > 0) book.addProperty("rating", rating);
        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create("http://localhost:" + port + "/books"))
                .header("Content-Type", "application/json")
                .header("Authorization", "Bearer " + authToken)
                .POST(HttpRequest.BodyPublishers.ofString(book.toString()))
                .build();
        client.send(request, HttpResponse.BodyHandlers.ofString());
    }

    private void addBookWithIsbn(String title, String author, String isbn, String readStatus) throws Exception {
        JsonObject book = new JsonObject();
        book.addProperty("title", title);
        book.addProperty("author", author);
        book.addProperty("isbn", isbn);
        book.addProperty("readStatus", readStatus);
        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create("http://localhost:" + port + "/books"))
                .header("Content-Type", "application/json")
                .header("Authorization", "Bearer " + authToken)
                .POST(HttpRequest.BodyPublishers.ofString(book.toString()))
                .build();
        client.send(request, HttpResponse.BodyHandlers.ofString());
    }

    // --- Protocol tests ---

    @Test
    void t01_testInitialize() throws Exception {
        String body = jsonRpc(1, "initialize", "{\"protocolVersion\":\"2025-03-26\",\"capabilities\":{},\"clientInfo\":{\"name\":\"test\",\"version\":\"1.0\"}}");
        HttpResponse<String> response = mcpPost(body);
        assertEquals(200, response.statusCode());

        JsonObject json = JsonParser.parseString(response.body()).getAsJsonObject();
        assertEquals("2.0", json.get("jsonrpc").getAsString());
        assertEquals(1, json.get("id").getAsInt());

        JsonObject result = json.getAsJsonObject("result");
        assertEquals("2025-03-26", result.get("protocolVersion").getAsString());
        assertNotNull(result.getAsJsonObject("capabilities").getAsJsonObject("tools"));

        JsonObject serverInfo = result.getAsJsonObject("serverInfo");
        assertEquals("bookshelf-mcp", serverInfo.get("name").getAsString());
        assertEquals("1.0.0", serverInfo.get("version").getAsString());
    }

    @Test
    void t02_testInitializedNotification() throws Exception {
        String body = "{\"jsonrpc\":\"2.0\",\"method\":\"notifications/initialized\"}";
        HttpResponse<String> response = mcpPost(body);
        assertEquals(202, response.statusCode());
    }

    @Test
    void t03_testToolsList() throws Exception {
        String body = jsonRpc(2, "tools/list", "{}");
        HttpResponse<String> response = mcpPost(body);
        assertEquals(200, response.statusCode());

        JsonObject json = JsonParser.parseString(response.body()).getAsJsonObject();
        JsonArray tools = json.getAsJsonObject("result").getAsJsonArray("tools");
        assertEquals(19, tools.size());

        // Verify all tool names are present
        var toolNames = new java.util.HashSet<String>();
        for (var tool : tools) {
            toolNames.add(tool.getAsJsonObject().get("name").getAsString());
            // Each tool should have description and inputSchema
            assertNotNull(tool.getAsJsonObject().get("description"));
            assertNotNull(tool.getAsJsonObject().get("inputSchema"));
        }
        assertTrue(toolNames.contains("check_book"));
        assertTrue(toolNames.contains("search_books"));
        assertTrue(toolNames.contains("list_books"));
        assertTrue(toolNames.contains("get_book_by_isbn"));
        assertTrue(toolNames.contains("get_bookshelf_stats"));
        assertTrue(toolNames.contains("list_series"));
        assertTrue(toolNames.contains("update_series"));
        assertTrue(toolNames.contains("list_purchase_suggestions"));
        assertTrue(toolNames.contains("list_series_books"));
        assertTrue(toolNames.contains("upsert_series_book"));
        assertTrue(toolNames.contains("delete_series_book"));
    }

    @Test
    void t04_testPing() throws Exception {
        String body = jsonRpc(9, "ping", "{}");
        HttpResponse<String> response = mcpPost(body);
        assertEquals(200, response.statusCode());

        JsonObject json = JsonParser.parseString(response.body()).getAsJsonObject();
        assertNotNull(json.getAsJsonObject("result"));
    }

    @Test
    void t05_testUnknownMethod() throws Exception {
        String body = jsonRpc(10, "unknown/method", "{}");
        HttpResponse<String> response = mcpPost(body);
        assertEquals(200, response.statusCode());

        JsonObject json = JsonParser.parseString(response.body()).getAsJsonObject();
        JsonObject error = json.getAsJsonObject("error");
        assertEquals(-32601, error.get("code").getAsInt());
        assertTrue(error.get("message").getAsString().contains("Method not found"));
    }

    @Test
    void t06_testInvalidJson() throws Exception {
        HttpResponse<String> response = mcpPost("not valid json {{{");
        assertEquals(200, response.statusCode());

        JsonObject json = JsonParser.parseString(response.body()).getAsJsonObject();
        JsonObject error = json.getAsJsonObject("error");
        assertEquals(-32700, error.get("code").getAsInt());
    }

    @Test
    void t07_testEmptyBody() throws Exception {
        HttpResponse<String> response = mcpPost("");
        assertEquals(200, response.statusCode());

        JsonObject json = JsonParser.parseString(response.body()).getAsJsonObject();
        JsonObject error = json.getAsJsonObject("error");
        assertEquals(-32700, error.get("code").getAsInt());
    }

    // --- Tool: check_book ---

    @Test
    void t10_testCheckBookByIsbn() throws Exception {
        addBookWithIsbn("Dune", "Frank Herbert", "9780441013593", "FINISHED");

        String body = toolCall(3, "check_book", "{\"title\":\"Dune\",\"isbn\":\"9780441013593\"}");
        HttpResponse<String> response = mcpPost(body);
        String text = getToolResultText(response);
        assertTrue(text.contains("Dune"));
        assertTrue(text.contains("Frank Herbert"));
        assertTrue(text.contains("on your shelf"));
    }

    @Test
    void t11_testCheckBookByTitle() throws Exception {
        addBook("Dune", "Frank Herbert", "FINISHED", 5);

        String body = toolCall(3, "check_book", "{\"title\":\"Dune\"}");
        HttpResponse<String> response = mcpPost(body);
        String text = getToolResultText(response);
        assertTrue(text.contains("Dune"));
        assertTrue(text.contains("Frank Herbert"));
    }

    @Test
    void t12_testCheckBookByTitleAndAuthor() throws Exception {
        addBook("Dune", "Frank Herbert", "FINISHED", 5);
        addBook("Dune Messiah", "Frank Herbert", "WANT_TO_READ", 0);

        String body = toolCall(3, "check_book", "{\"title\":\"Dune\",\"author\":\"Frank Herbert\"}");
        HttpResponse<String> response = mcpPost(body);
        String text = getToolResultText(response);
        assertTrue(text.contains("Dune"));
        assertTrue(text.contains("Frank Herbert"));
    }

    @Test
    void t13_testCheckBookNotFound() throws Exception {
        String body = toolCall(3, "check_book", "{\"title\":\"Nonexistent Book\"}");
        HttpResponse<String> response = mcpPost(body);
        String text = getToolResultText(response);
        assertTrue(text.toLowerCase().contains("no book found"));
    }

    // --- Tool: search_books ---

    @Test
    void t20_testSearchBooks() throws Exception {
        addBook("Dune", "Frank Herbert", "FINISHED", 5);
        addBook("Project Hail Mary", "Andy Weir", "READING", 4);

        String body = toolCall(4, "search_books", "{\"query\":\"dune\"}");
        HttpResponse<String> response = mcpPost(body);
        String text = getToolResultText(response);
        assertTrue(text.contains("Dune"));
        assertTrue(text.contains("1 book(s)"));
    }

    @Test
    void t21_testSearchBooksNoResults() throws Exception {
        String body = toolCall(4, "search_books", "{\"query\":\"zzzzz\"}");
        HttpResponse<String> response = mcpPost(body);
        String text = getToolResultText(response);
        assertTrue(text.toLowerCase().contains("no books found"));
    }

    // --- Tool: list_books ---

    @Test
    void t30_testListBooksAll() throws Exception {
        addBook("Dune", "Frank Herbert", "FINISHED", 5);
        addBook("Project Hail Mary", "Andy Weir", "READING", 4);

        String body = toolCall(5, "list_books", "{}");
        HttpResponse<String> response = mcpPost(body);
        String text = getToolResultText(response);
        assertTrue(text.contains("2 book(s)"));
        assertTrue(text.contains("Dune"));
        assertTrue(text.contains("Project Hail Mary"));
    }

    @Test
    void t31_testListBooksByStatus() throws Exception {
        addBook("Dune", "Frank Herbert", "FINISHED", 5);
        addBook("Project Hail Mary", "Andy Weir", "READING", 4);

        String body = toolCall(5, "list_books", "{\"readStatus\":\"READING\"}");
        HttpResponse<String> response = mcpPost(body);
        String text = getToolResultText(response);
        assertTrue(text.contains("1 book(s)"));
        assertTrue(text.contains("Project Hail Mary"));
        assertFalse(text.contains("Dune"));
    }

    @Test
    void t32_testListBooksInvalidStatus() throws Exception {
        String body = toolCall(5, "list_books", "{\"readStatus\":\"INVALID\"}");
        HttpResponse<String> response = mcpPost(body);
        String text = getToolResultText(response);
        assertTrue(text.contains("Invalid readStatus"));
    }

    // --- Tool: get_book_by_isbn ---

    @Test
    void t40_testGetBookByIsbn() throws Exception {
        addBookWithIsbn("Dune", "Frank Herbert", "9780441013593", "FINISHED");

        String body = toolCall(6, "get_book_by_isbn", "{\"isbn\":\"9780441013593\"}");
        HttpResponse<String> response = mcpPost(body);
        String text = getToolResultText(response);
        assertTrue(text.contains("Dune"));
        assertTrue(text.contains("Frank Herbert"));
        assertTrue(text.contains("9780441013593"));
    }

    @Test
    void t41_testGetBookByIsbnNotFound() throws Exception {
        String body = toolCall(6, "get_book_by_isbn", "{\"isbn\":\"0000000000\"}");
        HttpResponse<String> response = mcpPost(body);
        String text = getToolResultText(response);
        assertTrue(text.toLowerCase().contains("no book found"));
    }

    // --- Tool: get_bookshelf_stats ---

    @Test
    void t50_testGetBookshelfStats() throws Exception {
        addBook("Dune", "Frank Herbert", "FINISHED", 5);
        addBook("Project Hail Mary", "Andy Weir", "READING", 4);
        addBook("The Hobbit", "J.R.R. Tolkien", "WANT_TO_READ", 0);

        String body = toolCall(7, "get_bookshelf_stats", "{}");
        HttpResponse<String> response = mcpPost(body);
        String text = getToolResultText(response);
        assertTrue(text.contains("3 book(s)"));
        assertTrue(text.contains("Want to read: 1"));
        assertTrue(text.contains("Reading: 1"));
        assertTrue(text.contains("Finished: 1"));
        assertTrue(text.contains("Average rating"));
    }

    @Test
    void t51_testGetBookshelfStatsEmpty() throws Exception {
        String body = toolCall(7, "get_bookshelf_stats", "{}");
        HttpResponse<String> response = mcpPost(body);
        String text = getToolResultText(response);
        assertTrue(text.toLowerCase().contains("empty"));
    }

    // --- Tool error handling ---

    @Test
    void t60_testUnknownTool() throws Exception {
        String body = toolCall(8, "nonexistent_tool", "{}");
        HttpResponse<String> response = mcpPost(body);

        JsonObject json = JsonParser.parseString(response.body()).getAsJsonObject();
        JsonObject result = json.getAsJsonObject("result");
        assertTrue(result.get("isError").getAsBoolean());
        String text = result.getAsJsonArray("content").get(0).getAsJsonObject().get("text").getAsString();
        assertTrue(text.contains("Unknown tool"));
    }

    // --- Authentication (POST /mcp must not be public) ---

    @Test
    void t70_listBooksWithoutTokenIsRejectedAndLeaksNothing() throws Exception {
        addBook("Secret Diary", "Private Author", "READING", 0);

        HttpResponse<String> response = mcpPostWithAuthHeader(toolCall(1, "list_books", "{}"), null);

        assertEquals(401, response.statusCode());
        assertFalse(response.body().contains("Secret Diary"), "401 body must not contain library data");
    }

    @Test
    void t71_everyMcpMethodRequiresAuth() throws Exception {
        String[] bodies = {
            jsonRpc(1, "initialize", "{}"),
            jsonRpc(2, "tools/list", "{}"),
            jsonRpc(3, "ping", "{}"),
            toolCall(4, "search_books", "{\"query\":\"a\"}"),
            toolCall(5, "get_bookshelf_stats", "{}"),
        };
        for (String body : bodies) {
            assertEquals(401, mcpPostWithAuthHeader(body, null).statusCode(), body);
        }
    }

    @Test
    void t72_invalidOrTamperedTokenIsRejected() throws Exception {
        String body = toolCall(1, "list_books", "{}");
        assertEquals(401, mcpPostWithAuthHeader(body, "Bearer not-a-jwt").statusCode());
        assertEquals(401, mcpPostWithAuthHeader(body, "Bearer " + authToken + "x").statusCode());
        assertEquals(401, mcpPostWithAuthHeader(body, authToken).statusCode(), "missing 'Bearer ' prefix");
        assertEquals(401, mcpPostWithAuthHeader(body, "Bearer ").statusCode());
    }

    @Test
    void t73_tokenSignedWithOtherSecretIsRejected() throws Exception {
        String forged = new JwtUtil("some-other-secret")
                .createToken(java.util.UUID.randomUUID(), "attacker");
        HttpResponse<String> response = mcpPostWithAuthHeader(toolCall(1, "list_books", "{}"), "Bearer " + forged);
        assertEquals(401, response.statusCode());
    }

    @Test
    void t74_validJwtIsAccepted() throws Exception {
        addBook("Visible Book", "Some Author", "FINISHED", 0);
        HttpResponse<String> response = mcpPost(toolCall(1, "list_books", "{}"));
        assertEquals(200, response.statusCode());
        assertTrue(getToolResultText(response).contains("Visible Book"));
    }

    // --- Format and series ---

    private void addSeriesBook(String title, String format, String series, double number) throws Exception {
        addSeriesBook(title, format, series, Double.valueOf(number));
    }

    private void addSeriesBook(String title, String format, String series, Double number) throws Exception {
        JsonObject book = new JsonObject();
        book.addProperty("title", title);
        book.addProperty("author", "Will Wight");
        book.addProperty("readStatus", "FINISHED");
        if (format != null) book.addProperty("format", format);
        if (series != null) book.addProperty("series", series);
        if (series != null && number != null) book.addProperty("seriesNumber", number);
        client.send(HttpRequest.newBuilder()
                .uri(URI.create("http://localhost:" + port + "/books"))
                .header("Content-Type", "application/json")
                .header("Authorization", "Bearer " + authToken)
                .POST(HttpRequest.BodyPublishers.ofString(book.toString()))
                .build(), HttpResponse.BodyHandlers.ofString());
    }

    private String callText(String tool, String args) throws Exception {
        return getToolResultText(mcpPost(toolCall(1, tool, args)));
    }

    @Test
    void t80_listBooksFiltersByFormatAndSeries() throws Exception {
        addSeriesBook("Unsouled", "AUDIOBOOK", "Cradle", 1);
        addSeriesBook("Soulsmith", "EBOOK", "Cradle", 2);
        addSeriesBook("Other", "AUDIOBOOK", null, 0);

        String audio = callText("list_books", "{\"format\":\"audiobook\"}");
        assertTrue(audio.contains("Unsouled") && audio.contains("Other") && !audio.contains("Soulsmith"), audio);

        String series = callText("list_books", "{\"series\":\" cradle \"}");
        assertTrue(series.contains("Unsouled") && series.contains("Soulsmith") && !series.contains("Other"), series);

        String both = callText("list_books", "{\"format\":\"EBOOK\",\"series\":\"Cradle\"}");
        assertTrue(both.contains("Soulsmith") && !both.contains("Unsouled"), both);

        assertEquals("format must be one of AUDIOBOOK, EBOOK, PRINT", callText("list_books", "{\"format\":\"vinyl\"}"));
    }

    @Test
    void t80b_listBooksShowsSeries() throws Exception {
        addSeriesBook("Unsouled", "AUDIOBOOK", "Cradle Line", 1);
        addSeriesBook("Half", "EBOOK", "Cradle Line", 1.5);
        addSeriesBook("Solo", "EBOOK", "Cradle Line", (Double) null);
        String text = callText("list_books", "{\"series\":\"Cradle Line\"}");
        assertTrue(text.contains("[Cradle Line #1]") && !text.contains("#1.0"), text);
        assertTrue(text.contains("[Cradle Line #1.5]"), text);
        assertTrue(text.contains("[Cradle Line]"), text);
    }

    @Test
    void t81_listSeriesShowsStatusLine() throws Exception {
        addSeriesBook("Unsouled", "AUDIOBOOK", "Cradle Test", 1);
        String text = callText("list_series", "{}");
        assertTrue(text.contains("Cradle Test: "), text);
        assertTrue(text.contains("| latest: — | upcoming: — (checked never)"), text);
    }

    @Test
    void t82_updateSeriesIsVisibleInListSeries() throws Exception {
        addSeriesBook("Unsouled", "AUDIOBOOK", "Cradle Upd", 1);
        String updated = callText("update_series",
                "{\"name\":\"Cradle Upd\",\"upcoming\":\"Book 12 in 2027\",\"checked_at\":\"2026-12-01\"}");
        assertTrue(updated.contains("upcoming: Book 12 in 2027 (checked 2026-12-01)"), updated);
        String list = callText("list_series", "{\"active_only\":false}");
        assertTrue(list.contains("Cradle Upd: ") && list.contains("upcoming: Book 12 in 2027 (checked 2026-12-01)"), list);
        // Absent keys are unchanged; explicit null clears.
        callText("update_series", "{\"name\":\"Cradle Upd\",\"latest_released\":\"Book 11\"}");
        String kept = callText("list_series", "{}");
        assertTrue(kept.contains("latest: Book 11 | upcoming: Book 12 in 2027"), kept);
        callText("update_series", "{\"name\":\"Cradle Upd\",\"upcoming\":null}");
        assertTrue(callText("list_series", "{}").contains("latest: Book 11 | upcoming: — "));
    }

    @Test
    void t83_updateSeriesUnknownAndInvalid() throws Exception {
        String missing = callText("update_series", "{\"name\":\"No Such Series\",\"upcoming\":\"x\"}");
        assertTrue(missing.toLowerCase().contains("not found"), missing);
        addSeriesBook("Unsouled", "AUDIOBOOK", "Cradle Bad", 1);
        String bad = callText("update_series", "{\"name\":\"Cradle Bad\",\"checked_at\":\"yesterday\"}");
        assertFalse(bad.isBlank());
        assertTrue(callText("update_series", "{}").toLowerCase().contains("name"));
    }

    @Test
    void t90_upsertThenSuggestionsAndListSeriesBooks() throws Exception {
        addSeriesBook("Book One", "EBOOK", "Sug Series", 1);
        String saved = callText("upsert_series_book",
                "{\"series\":\"Sug Series\",\"number\":2,\"title\":\"Book Two\",\"release_date\":\"2020-01-02\"}");
        assertTrue(saved.contains("#2 Book Two"), saved);
        assertFalse(saved.contains("2.0"), saved);
        callText("upsert_series_book", "{\"series\":\"Sug Series\",\"number\":2.5,\"title\":\"Novella\"}");
        callText("upsert_series_book", "{\"series\":\"Sug Series\",\"number\":1,\"title\":\"Book One\"}");
        String sug = callText("list_purchase_suggestions", "{\"series\":\"sug series\"}");
        assertTrue(sug.startsWith("Sug Series ("), sug);
        assertTrue(sug.contains("  #2 Book Two — out 2020-01-02"), sug);
        assertTrue(sug.contains("#2.5 Novella"), sug);
        assertFalse(sug.contains("#1 "), sug);
        String all = callText("list_series_books", "{\"series\":\"Sug Series\"}");
        assertTrue(all.contains("#1 Book One") && all.contains("[owned]"), all);
        assertTrue(all.contains("#2 Book Two — 2020-01-02"), all);
    }

    @Test
    void t91_deleteSeriesBook() throws Exception {
        addSeriesBook("Book One", "EBOOK", "Del Series", 1);
        callText("upsert_series_book", "{\"series\":\"Del Series\",\"number\":3,\"title\":\"Three\"}");
        assertEquals("Deleted #3 from Del Series.", callText("delete_series_book", "{\"series\":\"Del Series\",\"number\":3}"));
        assertEquals("Not found.", callText("delete_series_book", "{\"series\":\"Del Series\",\"number\":3}"));
        assertFalse(callText("list_series_books", "{\"series\":\"Del Series\"}").contains("Three"));
        assertEquals("No purchase suggestions.", callText("list_purchase_suggestions", "{\"series\":\"Del Series\"}"));
    }

    @Test
    void t92_seriesBookErrorsAreToolText() throws Exception {
        addSeriesBook("Book One", "EBOOK", "Err Series", 1);
        String bad = callText("upsert_series_book",
                "{\"series\":\"Err Series\",\"number\":2,\"url\":\"http://x.example\"}");
        assertTrue(bad.contains("https://"), bad);
        String missing = callText("upsert_series_book", "{\"series\":\"No Such Series\",\"number\":2}");
        assertTrue(missing.toLowerCase().contains("not found"), missing);
        assertTrue(callText("list_series_books", "{\"series\":\"No Such Series\"}").toLowerCase().contains("not found"));
        assertEquals("Please provide the series name and book number.", callText("upsert_series_book", "{\"series\":\"Err Series\"}"));
        assertEquals("Please provide the series name and book number.", callText("delete_series_book", "{\"number\":\"x\",\"series\":\"a\"}"));
    }

    // --- add_book / update_book ---

    private com.bookshelf.domain.model.Book only() {
        assertEquals(1, repository.findAll().size());
        return repository.findById(repository.findAll().get(0).getId()).orElseThrow();
    }

    @Test
    void w01_addBookStoresGivenFields() throws Exception {
        String text = callText("add_book", "{\"title\":\"Dune\",\"author\":\"Frank Herbert\",\"read_status\":\"finished\","
                + "\"rating\":4.5,\"finished_at\":\"2024-05-01\",\"format\":\"print\",\"series\":\"Dune\",\"series_number\":1}");
        var b = only();
        assertTrue(text.startsWith("Added:") && text.contains("Title: Dune") && text.contains(b.getId().toString()), text);
        assertEquals("FINISHED", b.getReadStatus().name());
        assertEquals(9, b.getRating());
        assertEquals("2024-05-01", b.getFinishedAt());
        assertEquals("PRINT", b.getFormat().name());
        assertEquals("Dune", b.getSeries());
        assertEquals(1.0, b.getSeriesNumber());
    }

    @Test
    void w02_addBookByIsbnAloneDefaultsToWantToRead() throws Exception {
        callText("add_book", "{\"isbn\":\"978-0-441-17271-9\"}");
        assertEquals("9780441172719", only().getIsbn());
        assertEquals("WANT_TO_READ", only().getReadStatus().name());
    }

    @Test
    void w03_addBookReportsADuplicateUnlessAllowed() throws Exception {
        callText("add_book", "{\"title\":\"Dune\",\"author\":\"Frank Herbert\",\"isbn\":\"9780441172719\"}");
        String id = only().getId().toString();
        for (String args : new String[] {"\"title\":\" dune \",\"author\":\"FRANK HERBERT\"", "\"isbn\":\"9780441172719\""}) {
            String text = callText("add_book", "{" + args + "}");
            assertTrue(text.startsWith("Not added") && text.contains(id) && text.contains("allow_duplicate"), text);
        }
        assertEquals(1, repository.findAll().size());
        callText("add_book", "{\"title\":\"Dune\",\"author\":\"Someone Else\"}");
        callText("add_book", "{\"title\":\"Dune\",\"author\":\"Frank Herbert\",\"allow_duplicate\":true}");
        assertEquals(3, repository.findAll().size());
    }

    @Test
    void w04_invalidAddStoresNothing() throws Exception {
        String base = "{\"title\":\"T\",\"author\":\"A\",";
        assertTrue(callText("add_book", "{\"title\":\"T\"}").contains("author is required"));
        assertTrue(callText("add_book", base + "\"isbn\":\"123\"}").contains("Invalid ISBN"));
        assertTrue(callText("add_book", base + "\"rating\":4.2}").contains("Rating must be"));
        assertTrue(callText("add_book", base + "\"rating\":\"good\"}").contains("rating must be a number"));
        assertTrue(callText("add_book", base + "\"read_status\":\"DONE\"}").contains("read_status must be one of"));
        assertTrue(callText("add_book", base + "\"readStatus\":\"READING\"}").contains("Unknown argument: readStatus"));
        assertTrue(repository.findAll().isEmpty());
    }

    @Test
    void w05_updateBookByTitleChangesOnlyGivenFields() throws Exception {
        callText("add_book", "{\"title\":\"Dune\",\"author\":\"Frank Herbert\",\"review\":\"Sand\"}");
        String today = java.time.LocalDate.now().toString();
        String text = callText("update_book", "{\"title\":\"dune\",\"read_status\":\"READING\",\"progress\":40}");
        assertTrue(text.startsWith("Updated:") && text.contains("Status: READING") && text.contains("Started: " + today), text);
        assertEquals(40, only().getReadingProgress());
        assertEquals(today, only().getStartedAt());
        assertEquals("Sand", only().getReview());

        callText("update_book", "{\"id\":\"" + only().getId() + "\",\"read_status\":\"FINISHED\",\"rating\":5,\"review\":null}");
        assertEquals("FINISHED", only().getReadStatus().name());
        assertEquals(today, only().getFinishedAt());
        assertEquals(10, only().getRating());
        assertNull(only().getReview());
    }

    @Test
    void w06_updateBookWithSeveralOrPartialMatchesChangesNothing() throws Exception {
        callText("add_book", "{\"title\":\"Swarm\",\"author\":\"B. V. Larson\"}");
        callText("add_book", "{\"title\":\"Swarm\",\"author\":\"Guy Garcia\"}");
        String several = callText("update_book", "{\"title\":\"Swarm\",\"rating\":3}");
        assertTrue(several.startsWith("Nothing changed"), several);
        for (var b : repository.findAll()) {
            assertTrue(several.contains(b.getId().toString()), several);
            assertEquals(0, b.getRating());
        }
        String partial = callText("update_book", "{\"title\":\"Swar\",\"rating\":3}");
        assertTrue(partial.startsWith("Nothing changed") && partial.contains("Guy Garcia"), partial);

        assertTrue(callText("update_book", "{\"title\":\"Swarm\",\"author\":\"larson\",\"rating\":3}").startsWith("Updated:"));
        assertEquals(1, repository.findAll().stream().filter(b -> b.getRating() == 6).count());
    }

    @Test
    void w07_updateBookByIsbnWithTwoCopiesChangesNothing() throws Exception {
        String add = "{\"isbn\":\"9780441172719\",\"allow_duplicate\":true}";
        callText("add_book", add);
        assertTrue(callText("update_book", "{\"isbn\":\"978-0441172719\",\"rating\":2}").startsWith("Updated:"));
        callText("add_book", add);
        assertTrue(callText("update_book", "{\"isbn\":\"9780441172719\",\"rating\":4}").startsWith("Nothing changed"));
        assertTrue(repository.findAll().stream().noneMatch(b -> b.getRating() == 8));
    }

    @Test
    void w08_updateBookErrorsLeaveTheBookUnchanged() throws Exception {
        callText("add_book", "{\"title\":\"Dune\",\"author\":\"Frank Herbert\",\"rating\":3}");
        String id = "\"id\":\"" + only().getId() + "\"";
        assertTrue(callText("update_book", "{" + id + ",\"title\":\"New title\",\"rating\":4}").contains("exactly one of"));
        assertTrue(callText("update_book", "{\"rating\":4}").contains("exactly one of"));
        assertTrue(callText("update_book", "{" + id + "}").contains("No fields to change"));
        assertTrue(callText("update_book", "{" + id + ",\"read_status\":null}").contains("read_status cannot be cleared"));
        assertTrue(callText("update_book", "{" + id + ",\"progress\":101}").contains("between 0 and 100"));
        assertTrue(callText("update_book", "{" + id + ",\"progress\":10.5}").contains("progress must be a whole number"));
        assertTrue(callText("update_book", "{" + id + ",\"rating\":4,\"stars\":4}").contains("Unknown argument: stars"));
        assertTrue(callText("update_book", "{\"id\":\"nope\",\"rating\":4}").contains("No book found"));
        assertTrue(callText("update_book", "{\"title\":\"Missing\",\"rating\":4}").contains("No book found"));
        assertEquals(6, only().getRating());
        assertEquals("Dune", only().getTitle());
    }

    // --- list_shelves / save_shelf / add_to_shelf / remove_from_shelf ---

    private com.bookshelf.domain.model.Shelf onlyShelf() {
        assertEquals(1, shelfRepository.findAll().size());
        return shelfRepository.findById(shelfRepository.findAll().get(0).getId()).orElseThrow();
    }

    @Test
    void x01_saveShelfCreatesAndChangesOnlyGivenFields() throws Exception {
        String text = callText("save_shelf", "{\"name\":\" Space \",\"description\":\"Far out\",\"notes\":\"N\",\"color\":\"#112233\"}");
        assertTrue(text.startsWith("Created:") && text.contains("Space") && text.contains(onlyShelf().getId().toString()), text);
        assertEquals("Space", onlyShelf().getName());
        assertEquals("#112233", onlyShelf().getColor());

        text = callText("save_shelf", "{\"shelf\":\"space\",\"name\":\"Space opera\",\"notes\":null}");
        assertTrue(text.startsWith("Updated:") && text.contains("Space opera"), text);
        assertEquals("Space opera", onlyShelf().getName());
        assertEquals("Far out", onlyShelf().getDescription());
        assertNull(onlyShelf().getNotes());

        callText("save_shelf", "{\"shelf\":\"" + onlyShelf().getId() + "\",\"color\":\"#445566\"}");
        assertEquals("#445566", onlyShelf().getColor());
    }

    @Test
    void x02_saveShelfErrorsChangeNothing() throws Exception {
        callText("save_shelf", "{\"name\":\"Space\",\"color\":\"#112233\"}");
        assertTrue(callText("save_shelf", "{\"name\":\"SPACE\"}").contains("Shelf name already exists"));
        assertTrue(callText("save_shelf", "{}").contains("name is required"));
        assertTrue(callText("save_shelf", "{\"name\":\"" + "x".repeat(101) + "\"}").contains("100 characters"));
        assertTrue(callText("save_shelf", "{\"name\":\"New\",\"color\":\"red\"}").contains("Invalid color"));
        assertTrue(callText("save_shelf", "{\"name\":\"New\",\"colour\":\"#112233\"}").contains("Unknown argument: colour"));
        String missing = callText("save_shelf", "{\"shelf\":\"Spase\",\"notes\":\"x\"}");
        assertTrue(missing.contains("No shelf") && missing.contains("Space"), missing);
        assertTrue(callText("save_shelf", "{\"shelf\":\"Space\"}").contains("No fields to change"));
        assertTrue(callText("save_shelf", "{\"shelf\":\"Space\",\"name\":null}").contains("name is required"));
        assertTrue(callText("save_shelf", "{\"shelf\":\"Space\",\"color\":null}").contains("color cannot be cleared"));
        assertTrue(callText("save_shelf", "{\"shelf\":\"Space\",\"name\":\"Changed\",\"color\":\"red\"}").contains("Invalid color"));
        assertEquals("Space", onlyShelf().getName());
        assertEquals("#112233", onlyShelf().getColor());
        assertNull(onlyShelf().getNotes());
    }

    @Test
    void x03_listShelvesAndTheBooksOnOne() throws Exception {
        assertEquals("No shelves.", callText("list_shelves", "{}"));
        callText("save_shelf", "{\"name\":\"Space\",\"description\":\"Far out\",\"notes\":\"Read soon\"}");
        callText("save_shelf", "{\"name\":\"Empty\"}");
        callText("add_book", "{\"title\":\"Dune\",\"author\":\"Frank Herbert\"}");
        callText("add_book", "{\"title\":\"Swarm\",\"author\":\"B. V. Larson\"}");
        callText("add_to_shelf", "{\"shelf\":\"Space\",\"title\":\"Swarm\"}");
        callText("add_to_shelf", "{\"shelf\":\"Space\",\"title\":\"Dune\"}");
        String all = callText("list_shelves", "{}");
        assertTrue(all.contains("Space (2 books)") && all.contains("Far out") && all.contains("Empty (0 books)"), all);
        assertFalse(all.contains("Dune"), all);
        String one = callText("list_shelves", "{\"shelf\":\"space\"}");
        assertTrue(one.contains("Read soon") && one.contains("1. Swarm by B. V. Larson") && one.contains("2. Dune"), one);
        assertTrue(callText("list_shelves", "{\"shelf\":\"Nope\"}").contains("No shelf"));
        assertTrue(callText("list_shelves", "{\"name\":\"Space\"}").contains("Unknown argument: name"));
    }

    @Test
    void x04_addToShelfAndRemoveFromShelf() throws Exception {
        callText("save_shelf", "{\"name\":\"Space\"}");
        callText("add_book", "{\"title\":\"Dune\",\"author\":\"Frank Herbert\"}");
        String args = "{\"shelf\":\"space\",\"title\":\"dune\"}";
        String added = callText("add_to_shelf", args);
        assertTrue(added.contains("Dune") && added.contains("Space"), added);
        assertEquals(1, onlyShelf().getBookCount());
        String again = callText("add_to_shelf", args);
        assertTrue(again.startsWith("Nothing changed") && again.contains("already on"), again);
        assertEquals(1, onlyShelf().getBookCount());

        assertTrue(callText("remove_from_shelf", args).contains("Dune"));
        assertEquals(0, onlyShelf().getBookCount());
        assertEquals("Dune", only().getTitle());
        String notThere = callText("remove_from_shelf", args);
        assertTrue(notThere.startsWith("Nothing changed") && notThere.contains("not on"), notThere);
    }

    @Test
    void x05_unclearShelfOrBookChangesNothing() throws Exception {
        callText("save_shelf", "{\"name\":\"Space\"}");
        callText("add_book", "{\"title\":\"Swarm\",\"author\":\"B. V. Larson\"}");
        callText("add_book", "{\"title\":\"Swarm\",\"author\":\"Guy Garcia\"}");
        String several = callText("add_to_shelf", "{\"shelf\":\"Space\",\"title\":\"Swarm\"}");
        assertTrue(several.startsWith("Nothing changed") && several.contains("Guy Garcia") && several.contains("(id "), several);
        assertTrue(callText("add_to_shelf", "{\"title\":\"Swarm\"}").contains("shelf is required"));
        assertTrue(callText("add_to_shelf", "{\"shelf\":\"Nope\",\"title\":\"Swarm\"}").contains("No shelf"));
        assertTrue(callText("add_to_shelf", "{\"shelf\":\"Space\"}").contains("exactly one of"));
        assertTrue(callText("add_to_shelf", "{\"shelf\":\"Space\",\"title\":\"Missing\"}").contains("No book found"));
        assertTrue(callText("add_to_shelf", "{\"shelf\":\"Space\",\"titel\":\"Swarm\"}").contains("Unknown argument: titel"));
        assertEquals(0, onlyShelf().getBookCount());
    }

    @Test
    void x06_removeFromShelfOnlyLooksAtBooksOnThatShelf() throws Exception {
        callText("save_shelf", "{\"name\":\"Space\"}");
        callText("add_book", "{\"title\":\"Swarm\",\"author\":\"B. V. Larson\"}");
        callText("add_book", "{\"title\":\"Swarm\",\"author\":\"Guy Garcia\"}");
        callText("add_to_shelf", "{\"shelf\":\"Space\",\"title\":\"Swarm\",\"author\":\"Larson\"}");
        String one = callText("remove_from_shelf", "{\"shelf\":\"Space\",\"title\":\"Swarm\"}");
        assertTrue(one.contains("Larson"), one);
        assertEquals(0, onlyShelf().getBookCount());

        callText("add_to_shelf", "{\"shelf\":\"Space\",\"title\":\"Swarm\",\"author\":\"Larson\"}");
        callText("add_to_shelf", "{\"shelf\":\"Space\",\"title\":\"Swarm\",\"author\":\"Garcia\"}");
        String both = callText("remove_from_shelf", "{\"shelf\":\"Space\",\"title\":\"Swarm\"}");
        assertTrue(both.startsWith("Nothing changed"), both);
        assertEquals(2, onlyShelf().getBookCount());
    }

    // --- list_goals / set_goal ---

    private static final int THIS_YEAR = java.time.LocalDate.now().getYear();

    private int target(int year) {
        return goalRepository.findByYear(year).orElseThrow().getTarget();
    }

    @Test
    void y01_setGoalCreatesThenChangesTheTarget() throws Exception {
        String text = callText("set_goal", "{\"target\":24}");
        assertTrue(text.startsWith("Goal set:") && text.contains(THIS_YEAR + ": 0 of 24 books"), text);
        text = callText("set_goal", "{\"year\":" + THIS_YEAR + ",\"target\":30}");
        assertTrue(text.startsWith("Goal changed from 24 books:") && text.contains("0 of 30 books"), text);
        callText("set_goal", "{\"year\":" + (THIS_YEAR + 1) + ",\"target\":\"12\"}");
        assertEquals(30, target(THIS_YEAR));
        assertEquals(12, target(THIS_YEAR + 1));
    }

    @Test
    void y02_setGoalErrorsChangeNothing() throws Exception {
        callText("set_goal", "{\"target\":24}");
        assertTrue(callText("set_goal", "{}").contains("target is required"));
        assertTrue(callText("set_goal", "{\"target\":null}").contains("target is required"));
        assertTrue(callText("set_goal", "{\"target\":0}").contains("target must be at least 1"));
        for (String bad : new String[] {"2.5", "\"many\"", "3000000000"}) {
            assertTrue(callText("set_goal", "{\"target\":" + bad + "}").contains("target must be a whole number"));
        }
        assertTrue(callText("set_goal", "{\"year\":1999,\"target\":5}").contains("year must be between 2000 and 2100"));
        assertTrue(callText("set_goal", "{\"year\":2101,\"target\":5}").contains("year must be between 2000 and 2100"));
        assertTrue(callText("set_goal", "{\"goal\":5,\"target\":5}").contains("Unknown argument: goal"));
        assertEquals(24, target(THIS_YEAR));
        assertEquals(1, goalRepository.findAll().size());
    }

    @Test
    void y03_listGoalsShowsProgress() throws Exception {
        assertEquals("No reading goals.", callText("list_goals", "{}"));
        callText("add_book", "{\"title\":\"A\",\"author\":\"X\",\"read_status\":\"FINISHED\"}");
        callText("add_book", "{\"title\":\"B\",\"author\":\"X\",\"read_status\":\"FINISHED\",\"finished_at\":\"" + (THIS_YEAR - 1) + "-05-01\"}");
        callText("add_book", "{\"title\":\"C\",\"author\":\"X\",\"read_status\":\"READING\"}");
        callText("set_goal", "{\"year\":" + (THIS_YEAR - 2) + ",\"target\":3}");
        callText("set_goal", "{\"year\":" + (THIS_YEAR - 1) + ",\"target\":1}");
        callText("set_goal", "{\"year\":" + THIS_YEAR + ",\"target\":1}");
        callText("set_goal", "{\"year\":" + (THIS_YEAR + 1) + ",\"target\":10}");
        String text = callText("list_goals", "{}");
        assertTrue(text.contains((THIS_YEAR - 2) + ": 0 of 3 books (0%), 3 short"), text);
        assertTrue(text.contains((THIS_YEAR - 1) + ": 1 of 1 books (100%), reached"), text);
        assertTrue(text.contains(THIS_YEAR + ": 1 of 1 books (100%), reached"), text);
        assertTrue(text.contains((THIS_YEAR + 1) + ": 0 of 10 books (0%), not started yet"), text);
        assertTrue(callText("list_goals", "{\"yaer\":2026}").contains("Unknown argument: yaer"));
    }
}
