package com.bookshelf;

import com.bookshelf.adapter.out.auth.Pbkdf2PasswordHasher;
import static org.junit.jupiter.api.Assertions.*;

import com.bookshelf.adapter.in.http.AuthController;
import com.bookshelf.adapter.out.auth.JwtUtil;
import com.bookshelf.adapter.out.auth.PasswordUtil;
import com.bookshelf.adapter.out.persistence.InMemoryUserRepository;
import com.bookshelf.domain.model.User;
import com.bookshelf.framework.http.HttpRequest;
import com.bookshelf.framework.http.HttpServer;
import com.bookshelf.framework.http.Router;
import java.net.InetAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpResponse;
import java.time.Instant;
import java.util.HashMap;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Password login hardening: Google-only accounts, username enumeration via timing,
 * and per-IP rate limiting of the auth endpoints.
 */
public class LoginSecurityTest {

    private InMemoryUserRepository users;
    private AuthController auth;
    private HttpServer server;

    @BeforeEach
    void setUp() {
        users = new InMemoryUserRepository();
        auth = new AuthController(users, new JwtUtil("test-secret"), new Pbkdf2PasswordHasher());
        auth.handleRegister(post("/auth/login", credentials("owner", "correct-password")));
    }

    @AfterEach
    void tearDown() {
        if (server != null) server.stop();
    }

    private static HttpRequest post(String path, String body) {
        return new HttpRequest("POST", path, new HashMap<>(), new HashMap<>(), body);
    }

    private static String credentials(String username, String password) {
        return "{\"username\":\"" + username + "\",\"password\":\"" + password + "\"}";
    }

    private int login(String username, String password) {
        return auth.handleLogin(post("/auth/login", credentials(username, password))).getStatusCode();
    }

    private void saveGoogleOnlyUser(String username) {
        User user = new User();
        user.setId(UUID.randomUUID());
        user.setUsername(username);
        user.setGoogleId("google-" + username);
        user.setEmail(username + "@example.com");
        user.setCreatedAt(Instant.now());
        users.save(user); // no password hash, no salt
    }

    // --- Google-only accounts ---

    @Test
    void passwordLoginForGoogleOnlyUserIs401NotACrash() {
        saveGoogleOnlyUser("googler");
        assertEquals(401, login("googler", "any-password"));
    }

    @Test
    void googleOnlyUserGetsTheSameErrorAsAWrongPassword() {
        saveGoogleOnlyUser("googler");
        String google = auth.handleLogin(post("/auth/login", credentials("googler", "x"))).getBody();
        String wrong = auth.handleLogin(post("/auth/login", credentials("owner", "wrong-password"))).getBody();
        assertEquals(wrong, google);
    }

    @Test
    void verifyPasswordRejectsMissingSaltOrHash() {
        assertFalse(PasswordUtil.verifyPassword("pw", null, null));
        String salt = PasswordUtil.generateSalt();
        assertFalse(PasswordUtil.verifyPassword("pw", salt, null));
        assertFalse(PasswordUtil.verifyPassword("pw", null, PasswordUtil.hashPassword("pw", salt)));
    }

    // --- Username enumeration ---

    @Test
    void unknownUserGetsTheSameErrorAsAWrongPassword() {
        String unknown = auth.handleLogin(post("/auth/login", credentials("nobody", "wrong-password"))).getBody();
        String wrong = auth.handleLogin(post("/auth/login", credentials("owner", "wrong-password"))).getBody();
        assertEquals(wrong, unknown);
    }

    /** Fastest of a few runs, to filter out GC/JIT noise. */
    private long minLoginNanos(String username) {
        long best = Long.MAX_VALUE;
        for (int i = 0; i < 3; i++) {
            long t = System.nanoTime();
            login(username, "wrong-password");
            best = Math.min(best, System.nanoTime() - t);
        }
        return best;
    }

    @Test
    void unknownUserLoginCostsAsMuchAsAWrongPassword() {
        saveGoogleOnlyUser("googler");
        login("owner", "warm-up"); // JIT warm-up

        long known = minLoginNanos("owner");
        long unknown = minLoginNanos("nobody");
        long googleOnly = minLoginNanos("googler");

        // Without the dummy hash an unknown user returns in microseconds versus ~100 ms of PBKDF2.
        assertTrue(unknown > known / 3, "unknown user: " + unknown / 1_000_000 + " ms vs " + known / 1_000_000 + " ms");
        assertTrue(googleOnly > known / 3, "google-only user: " + googleOnly / 1_000_000 + " ms vs " + known / 1_000_000 + " ms");
    }

    // --- Rate limiting over HTTP (wired as in App.main) ---

    private int startServerWithProductionLimiter() throws Exception {
        Router router = new Router();
        router.addRoute("POST", "/auth/login", auth::handleLogin);
        router.addRoute("POST", "/auth/register", auth::handleRegister);
        router.addRoute("POST", "/auth/google", auth::handleGoogleLogin);
        router.addRoute("GET", "/auth/config", auth::handleGetAuthConfig);
        server = new HttpServer(0, router, App.createAuthMiddleware(new JwtUtil("test-secret"), null),
            InetAddress.getLoopbackAddress()).withRateLimiter(App.createAuthRateLimiter());
        server.start();
        return server.getPort();
    }

    private static HttpResponse<String> httpPost(HttpClient client, int port, String path, String body) throws Exception {
        return client.send(java.net.http.HttpRequest.newBuilder()
                .uri(URI.create("http://127.0.0.1:" + port + path))
                .header("Content-Type", "application/json")
                .POST(java.net.http.HttpRequest.BodyPublishers.ofString(body)).build(),
            HttpResponse.BodyHandlers.ofString());
    }

    @Test
    void loginIsRateLimitedPerClient() throws Exception {
        int port = startServerWithProductionLimiter();
        HttpClient client = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();

        for (int i = 0; i < App.AUTH_RATE_LIMIT; i++) {
            assertEquals(401, httpPost(client, port, "/auth/login", credentials("owner", "guess-" + i)).statusCode());
        }
        HttpResponse<String> blocked = httpPost(client, port, "/auth/login", credentials("owner", "correct-password"));

        assertEquals(429, blocked.statusCode(), "even the right password is refused once limited");
        assertTrue(blocked.headers().firstValue("Retry-After").isPresent());
        assertTrue(blocked.body().contains("\"error\""));
    }

    @Test
    void registrationAndGoogleCountTowardsTheSameLimit() throws Exception {
        int port = startServerWithProductionLimiter();
        HttpClient client = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();

        for (int i = 0; i < App.AUTH_RATE_LIMIT; i++) {
            httpPost(client, port, "/auth/register", credentials("user" + i, "password123"));
        }
        assertEquals(429, httpPost(client, port, "/auth/register", credentials("another", "password123")).statusCode());
        assertEquals(429, httpPost(client, port, "/auth/google", "{\"credential\":\"x\"}").statusCode());
    }

    @Test
    void otherEndpointsAreNotLimited() throws Exception {
        int port = startServerWithProductionLimiter();
        HttpClient client = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();
        for (int i = 0; i < App.AUTH_RATE_LIMIT + 5; i++) {
            HttpResponse<String> resp = client.send(java.net.http.HttpRequest.newBuilder()
                .uri(URI.create("http://127.0.0.1:" + port + "/auth/config")).GET().build(),
                HttpResponse.BodyHandlers.ofString());
            assertEquals(200, resp.statusCode());
        }
    }
}
