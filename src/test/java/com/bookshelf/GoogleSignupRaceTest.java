package com.bookshelf;

import com.bookshelf.adapter.out.auth.Pbkdf2PasswordHasher;
import static org.junit.jupiter.api.Assertions.*;

import com.bookshelf.adapter.in.http.AuthController;
import com.bookshelf.adapter.out.auth.GoogleTokenVerifier;
import com.bookshelf.adapter.out.auth.JwtUtil;
import com.bookshelf.adapter.out.persistence.InMemoryUserRepository;
import com.bookshelf.domain.exception.DuplicateUserException;
import com.bookshelf.domain.model.User;
import com.bookshelf.framework.http.HttpRequest;
import com.bookshelf.framework.http.HttpResponse;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.security.interfaces.RSAPublicKey;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Google sign-up picks a free username and then saves, so another sign-up can take the name
 * (or, for a double-submitted first login, the Google account) in between. The repositories
 * below inject exactly that interleaving to make the race deterministic.
 */
public class GoogleSignupRaceTest {

    private static final String CLIENT_ID = "race-client.apps.googleusercontent.com";
    private static final String KID = "race-key";
    private static KeyPair keys;
    private final JwtUtil jwt = new JwtUtil("test-secret");

    @BeforeAll
    static void generateKeys() throws Exception {
        KeyPairGenerator kpg = KeyPairGenerator.getInstance("RSA");
        kpg.initialize(2048);
        keys = kpg.generateKeyPair();
    }

    private AuthController controller(InMemoryUserRepository repo) {
        GoogleTokenVerifier verifier = new GoogleTokenVerifier(CLIENT_ID, Map.of(KID, (RSAPublicKey) keys.getPublic()));
        return new AuthController(repo, jwt, new Pbkdf2PasswordHasher(), verifier, CLIENT_ID, true);
    }

    private static String credential(String sub, String email) throws Exception {
        JsonObject header = new JsonObject();
        header.addProperty("alg", "RS256");
        header.addProperty("kid", KID);
        JsonObject payload = new JsonObject();
        payload.addProperty("iss", "accounts.google.com");
        payload.addProperty("aud", CLIENT_ID);
        payload.addProperty("sub", sub);
        payload.addProperty("email", email);
        payload.addProperty("email_verified", true);
        payload.addProperty("exp", System.currentTimeMillis() / 1000 + 3600);
        Base64.Encoder enc = Base64.getUrlEncoder().withoutPadding();
        String input = enc.encodeToString(header.toString().getBytes(StandardCharsets.UTF_8))
            + "." + enc.encodeToString(payload.toString().getBytes(StandardCharsets.UTF_8));
        Signature sig = Signature.getInstance("SHA256withRSA");
        sig.initSign(keys.getPrivate());
        sig.update(input.getBytes(StandardCharsets.UTF_8));
        return input + "." + enc.encodeToString(sig.sign());
    }

    private static HttpResponse googleLogin(AuthController ac, String sub, String email) throws Exception {
        return ac.handleGoogleLogin(new HttpRequest("POST", "/auth/google", new HashMap<>(), new HashMap<>(),
            "{\"credential\":\"" + credential(sub, email) + "\"}"));
    }

    private static JsonObject user(HttpResponse resp) {
        return JsonParser.parseString(resp.getBody()).getAsJsonObject().getAsJsonObject("user");
    }

    private static User newUser(String username, String googleId) {
        User u = new User();
        u.setId(UUID.randomUUID());
        u.setUsername(username);
        u.setGoogleId(googleId);
        u.setCreatedAt(Instant.now());
        return u;
    }

    /** Before the first save, lets a "concurrent" request save {@code winner} first. */
    private static class InterleavingRepository extends InMemoryUserRepository {
        private final User winner;
        final AtomicInteger saves = new AtomicInteger();
        InterleavingRepository(User winner) { this.winner = winner; }
        @Override
        public synchronized User save(User user) {
            if (saves.getAndIncrement() == 0) super.save(winner);
            return super.save(user);
        }
    }

    @Test
    void usernameTakenBetweenCheckAndSaveIsRetriedWithTheNextName() throws Exception {
        InterleavingRepository repo = new InterleavingRepository(newUser("dave", "google-other"));

        HttpResponse resp = googleLogin(controller(repo), "google-dave", "dave@example.com");

        assertEquals(201, resp.getStatusCode(), "was a 409 before the retry");
        assertEquals("dave2", user(resp).get("username").getAsString());
        assertEquals(2, repo.count());
    }

    @Test
    void sameGoogleAccountCreatedConcurrentlyLogsIntoThatAccount() throws Exception {
        User winner = newUser("dave", "google-dave");
        InterleavingRepository repo = new InterleavingRepository(winner);

        HttpResponse resp = googleLogin(controller(repo), "google-dave", "dave@example.com");

        assertEquals(200, resp.getStatusCode(), "double-submitted first login must not fail");
        assertEquals(winner.getId().toString(), user(resp).get("id").getAsString());
        assertEquals(1, repo.count(), "no second account for the same Google identity");
    }

    @Test
    void persistentCollisionsGiveUpWith409() throws Exception {
        AtomicInteger attempts = new AtomicInteger();
        InMemoryUserRepository repo = new InMemoryUserRepository() {
            @Override
            public User save(User user) {
                attempts.incrementAndGet();
                throw new DuplicateUserException("always taken");
            }
        };
        HttpResponse resp = googleLogin(controller(repo), "google-x", "x@example.com");
        assertEquals(409, resp.getStatusCode());
        assertTrue(attempts.get() > 1 && attempts.get() <= 10, "bounded retries, got " + attempts.get());
    }

    @Test
    void concurrentSignupsWithTheSameNameAllSucceed() throws Exception {
        InMemoryUserRepository repo = new InMemoryUserRepository();
        AuthController ac = controller(repo);
        int n = 12;
        ExecutorService pool = Executors.newFixedThreadPool(n);
        CountDownLatch go = new CountDownLatch(1);
        List<Future<HttpResponse>> results = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            String sub = "google-sam-" + i;
            results.add(pool.submit(() -> {
                go.await();
                return googleLogin(ac, sub, "sam@example" + sub + ".com");
            }));
        }
        go.countDown();
        Set<String> usernames = new HashSet<>();
        for (Future<HttpResponse> f : results) {
            HttpResponse resp = f.get();
            assertEquals(201, resp.getStatusCode(), resp.getBody());
            usernames.add(user(resp).get("username").getAsString());
        }
        pool.shutdown();
        assertEquals(n, usernames.size(), "every account gets its own name");
        assertEquals(n, repo.count());
    }

    @Test
    void inMemoryRepositoryEnforcesTheDatabaseUniqueness() {
        InMemoryUserRepository repo = new InMemoryUserRepository();
        repo.save(newUser("amy", "google-amy"));
        assertThrows(DuplicateUserException.class, () -> repo.save(newUser("amy", null)));
        assertThrows(DuplicateUserException.class, () -> repo.save(newUser("amy2", "google-amy")));
        repo.save(newUser("bob", null));
        repo.save(newUser("cat", null)); // null Google IDs don't collide
        assertEquals(3, repo.count());
    }
}
