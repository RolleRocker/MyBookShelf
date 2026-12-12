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
import com.bookshelf.framework.http.Router;
import com.bookshelf.framework.http.SessionCookie;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.net.InetAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.List;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Browser sessions over real HTTP: login sets an HttpOnly cookie, the cookie authenticates
 * API calls, cross-site writes are refused, and logout clears it. Bearer tokens keep working
 * for API clients.
 */
public class CookieSessionTest {

    private static HttpServer server;
    private static HttpClient client;
    private static int port;
    private static InMemoryBookRepository books;
    private static String cookie;      // "bookshelf_session=<jwt>"
    private static String bearerToken;

    @BeforeAll
    static void start() throws Exception {
        books = new InMemoryBookRepository();
        InMemoryShelfRepository shelves = new InMemoryShelfRepository(books);
        JwtUtil jwt = new JwtUtil("test-secret");
        AuthController auth = new AuthController(new InMemoryUserRepository(), jwt, new Pbkdf2PasswordHasher());
        Router router = App.createRouter(
            new BookController(books, new BookService(books, null), shelves), new BookStatsController(books), new BookCsvController(books, new BookService(books, null)),
            new ShelfController(shelves, books), new McpController(books, shelves),
            new GoalController(new InMemoryGoalRepository(), books), auth);
        server = new HttpServer(0, router, App.createAuthMiddleware(jwt, null), InetAddress.getLoopbackAddress());
        server.start();
        port = server.getPort();
        client = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();
        for (int i = 0; i < 50; i++) {
            try (java.net.Socket s = new java.net.Socket(InetAddress.getLoopbackAddress(), port)) {
                break;
            } catch (IOException e) {
                Thread.sleep(50);
            }
        }
        HttpResponse<String> reg = send("POST", "/auth/register", "{\"username\":\"reader\",\"password\":\"password123\"}");
        assertEquals(201, reg.statusCode());
        cookie = sessionCookie(reg);
        bearerToken = JsonParser.parseString(reg.body()).getAsJsonObject().get("token").getAsString();
    }

    @AfterAll
    static void stop() {
        if (server != null) server.stop();
    }

    private static String origin() {
        return "http://localhost:" + port;
    }

    private static HttpResponse<String> send(String method, String path, String body, String... headers) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder().uri(URI.create(origin() + path))
            .header("Content-Type", "application/json")
            .method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body));
        for (int i = 0; i < headers.length; i += 2) b.header(headers[i], headers[i + 1]);
        return client.send(b.build(), HttpResponse.BodyHandlers.ofString());
    }

    private static String setCookieHeader(HttpResponse<String> resp) {
        List<String> values = resp.headers().allValues("Set-Cookie");
        assertEquals(1, values.size(), "expected one Set-Cookie, got " + values);
        return values.get(0);
    }

    private static String sessionCookie(HttpResponse<String> resp) {
        return setCookieHeader(resp).split(";")[0];
    }

    private static final String BOOK = "{\"title\":\"T\",\"author\":\"A\",\"readStatus\":\"READING\"}";

    @Test
    void loginSetsAnHttpOnlyStrictCookie() throws Exception {
        HttpResponse<String> resp = send("POST", "/auth/login", "{\"username\":\"reader\",\"password\":\"password123\"}",
            "Origin", origin());
        assertEquals(200, resp.statusCode());
        String c = setCookieHeader(resp);
        assertTrue(c.startsWith(SessionCookie.NAME + "="), c);
        assertTrue(c.contains("HttpOnly") && c.contains("SameSite=Strict") && c.contains("Path=/"), c);
    }

    @Test
    void failedLoginSetsNoCookie() throws Exception {
        HttpResponse<String> resp = send("POST", "/auth/login", "{\"username\":\"reader\",\"password\":\"wrong-pass\"}");
        assertEquals(401, resp.statusCode());
        assertTrue(resp.headers().allValues("Set-Cookie").isEmpty());
    }

    @Test
    void cookieAuthenticatesReads() throws Exception {
        assertEquals(200, send("GET", "/books", null, "Cookie", cookie).statusCode());
        assertEquals(401, send("GET", "/books", null).statusCode());
        assertEquals(401, send("GET", "/books", null, "Cookie", SessionCookie.NAME + "=forged.token.value").statusCode());
    }

    @Test
    void sameOriginWriteWithCookieWorks() throws Exception {
        assertEquals(201, send("POST", "/books", BOOK, "Cookie", cookie, "Origin", origin()).statusCode());
    }

    @Test
    void crossSiteWriteWithCookieIsRefusedAndChangesNothing() throws Exception {
        int before = books.findAll().size();
        HttpResponse<String> resp = send("POST", "/books", BOOK, "Cookie", cookie, "Origin", "https://evil.example");
        assertEquals(403, resp.statusCode());
        assertEquals(before, books.findAll().size());
    }

    @Test
    void cookieWriteWithoutOriginOrRefererIsRefused() throws Exception {
        assertEquals(403, send("POST", "/books", BOOK, "Cookie", cookie).statusCode());
        assertEquals(201, send("POST", "/books", BOOK, "Cookie", cookie, "Referer", origin() + "/").statusCode());
    }

    @Test
    void bearerTokenStillWorksForApiClients() throws Exception {
        assertEquals(201, send("POST", "/books", BOOK, "Authorization", "Bearer " + bearerToken).statusCode());
        assertEquals(200, send("POST", "/mcp", "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/list\",\"params\":{}}",
            "Authorization", "Bearer " + bearerToken).statusCode());
    }

    @Test
    void logoutClearsTheCookieEvenWithoutASession() throws Exception {
        HttpResponse<String> resp = send("POST", "/auth/logout", null, "Origin", origin());
        assertEquals(204, resp.statusCode());
        String c = setCookieHeader(resp);
        assertTrue(c.startsWith(SessionCookie.NAME + "=;") && c.contains("Max-Age=0"), c);
    }

    @Test
    void crossSiteLogoutAndLoginAreRefused() throws Exception {
        assertEquals(403, send("POST", "/auth/logout", null, "Origin", "https://evil.example").statusCode());
        assertEquals(403, send("POST", "/auth/login", "{\"username\":\"reader\",\"password\":\"password123\"}",
            "Origin", "https://evil.example").statusCode());
    }

    @Test
    void cookieIsSecureBehindAnHttpsProxy() throws Exception {
        HttpResponse<String> resp = send("POST", "/auth/login", "{\"username\":\"reader\",\"password\":\"password123\"}",
            "X-Forwarded-Proto", "https");
        assertTrue(setCookieHeader(resp).contains("; Secure"));
    }
}
