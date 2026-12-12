package com.bookshelf;

import com.bookshelf.adapter.out.auth.Pbkdf2PasswordHasher;
import static org.junit.jupiter.api.Assertions.*;

import com.bookshelf.adapter.in.http.AuthController;
import com.bookshelf.adapter.out.auth.GoogleTokenVerifier;
import com.bookshelf.adapter.out.auth.JwtUtil;
import com.bookshelf.adapter.out.persistence.InMemoryUserRepository;
import com.bookshelf.framework.http.HttpRequest;
import com.bookshelf.framework.http.HttpResponse;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.security.interfaces.RSAPublicKey;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Registration gating: with REGISTRATION_ENABLED off, only the very first account can be
 * created (bootstrap); afterwards new accounts are refused with 403, while existing users
 * can still log in.
 */
public class RegistrationTest {

    private static final String CLIENT_ID = "test-client-id.apps.googleusercontent.com";
    private static final String KID = "reg-test-key";
    private static KeyPair rsaKeyPair;

    private InMemoryUserRepository users;
    private JwtUtil jwtUtil;
    private GoogleTokenVerifier verifier;

    @BeforeAll
    static void generateKeys() throws Exception {
        KeyPairGenerator kpg = KeyPairGenerator.getInstance("RSA");
        kpg.initialize(2048);
        rsaKeyPair = kpg.generateKeyPair();
    }

    @BeforeEach
    void setUp() {
        users = new InMemoryUserRepository();
        jwtUtil = new JwtUtil("test-secret");
        verifier = new GoogleTokenVerifier(CLIENT_ID, Map.of(KID, (RSAPublicKey) rsaKeyPair.getPublic()));
    }

    private AuthController controller(boolean registrationEnabled) {
        return new AuthController(users, jwtUtil, new Pbkdf2PasswordHasher(), verifier, CLIENT_ID, registrationEnabled);
    }

    private static HttpRequest post(String path, String body) {
        return new HttpRequest("POST", path, new HashMap<>(), new HashMap<>(), body);
    }

    private static String credentials(String username) {
        return "{\"username\":\"" + username + "\",\"password\":\"password123\"}";
    }

    private static String error(HttpResponse resp) {
        return JsonParser.parseString(resp.getBody()).getAsJsonObject().get("error").getAsString();
    }

    private String googleCredential(String sub, String email) throws Exception {
        JsonObject header = new JsonObject();
        header.addProperty("alg", "RS256");
        header.addProperty("kid", KID);
        JsonObject payload = new JsonObject();
        payload.addProperty("iss", "accounts.google.com");
        payload.addProperty("aud", CLIENT_ID);
        payload.addProperty("sub", sub);
        payload.addProperty("email", email);
        payload.addProperty("exp", System.currentTimeMillis() / 1000 + 3600);
        Base64.Encoder enc = Base64.getUrlEncoder().withoutPadding();
        String signingInput = enc.encodeToString(header.toString().getBytes(StandardCharsets.UTF_8))
            + "." + enc.encodeToString(payload.toString().getBytes(StandardCharsets.UTF_8));
        Signature sig = Signature.getInstance("SHA256withRSA");
        sig.initSign(rsaKeyPair.getPrivate());
        sig.update(signingInput.getBytes(StandardCharsets.UTF_8));
        return signingInput + "." + enc.encodeToString(sig.sign());
    }

    private HttpRequest googleLogin(String sub, String email) throws Exception {
        return post("/auth/google", "{\"credential\":\"" + googleCredential(sub, email) + "\"}");
    }

    private boolean configSaysRegistrationOpen(AuthController ac) {
        HttpResponse resp = ac.handleGetAuthConfig(new HttpRequest("GET", "/auth/config", new HashMap<>(), new HashMap<>(), null));
        return JsonParser.parseString(resp.getBody()).getAsJsonObject().get("registrationOpen").getAsBoolean();
    }

    // --- Password registration ---

    @Test
    void closedRegistrationStillAllowsFirstUserToBootstrap() {
        HttpResponse resp = controller(false).handleRegister(post("/auth/register", credentials("owner")));
        assertEquals(201, resp.getStatusCode());
        assertEquals(1, users.count());
    }

    @Test
    void closedRegistrationRejectsSecondUser() {
        AuthController ac = controller(false);
        ac.handleRegister(post("/auth/register", credentials("owner")));

        HttpResponse resp = ac.handleRegister(post("/auth/register", credentials("stranger")));

        assertEquals(403, resp.getStatusCode());
        assertEquals("registration is disabled", error(resp));
        assertEquals(1, users.count(), "no account may be created");
        assertTrue(users.findByUsername("stranger").isEmpty());
    }

    @Test
    void closedRegistrationIsCheckedBeforeValidation() {
        // A refused request should not reveal validation details (e.g. whether a username exists).
        AuthController ac = controller(false);
        ac.handleRegister(post("/auth/register", credentials("owner")));

        assertEquals(403, ac.handleRegister(post("/auth/register", credentials("owner"))).getStatusCode());
        assertEquals(403, ac.handleRegister(post("/auth/register", "not json")).getStatusCode());
    }

    @Test
    void existingUserCanStillLoginWhenRegistrationClosed() {
        AuthController ac = controller(false);
        ac.handleRegister(post("/auth/register", credentials("owner")));

        HttpResponse resp = ac.handleLogin(post("/auth/login", credentials("owner")));

        assertEquals(200, resp.getStatusCode());
        String token = JsonParser.parseString(resp.getBody()).getAsJsonObject().get("token").getAsString();
        assertNotNull(jwtUtil.validateToken(token));
    }

    @Test
    void openRegistrationAllowsManyUsers() {
        AuthController ac = controller(true);
        assertEquals(201, ac.handleRegister(post("/auth/register", credentials("alice"))).getStatusCode());
        assertEquals(201, ac.handleRegister(post("/auth/register", credentials("bob"))).getStatusCode());
        assertEquals(2, users.count());
    }

    @Test
    void convenienceConstructorKeepsRegistrationOpen() {
        AuthController ac = new AuthController(users, jwtUtil, new Pbkdf2PasswordHasher());
        ac.handleRegister(post("/auth/register", credentials("alice")));
        assertEquals(201, ac.handleRegister(post("/auth/register", credentials("bob"))).getStatusCode());
    }

    // --- Google sign-in ---

    @Test
    void closedRegistrationRejectsNewGoogleUser() throws Exception {
        AuthController ac = controller(false);
        ac.handleRegister(post("/auth/register", credentials("owner")));

        HttpResponse resp = ac.handleGoogleLogin(googleLogin("google-stranger", "stranger@example.com"));

        assertEquals(403, resp.getStatusCode());
        assertEquals("registration is disabled", error(resp));
        assertTrue(users.findByGoogleId("google-stranger").isEmpty());
    }

    @Test
    void closedRegistrationAllowsFirstGoogleUserToBootstrap() throws Exception {
        HttpResponse resp = controller(false).handleGoogleLogin(googleLogin("google-owner", "owner@example.com"));
        assertEquals(201, resp.getStatusCode());
        assertTrue(users.findByGoogleId("google-owner").isPresent());
    }

    @Test
    void existingGoogleUserCanStillLoginWhenRegistrationClosed() throws Exception {
        AuthController ac = controller(false);
        assertEquals(201, ac.handleGoogleLogin(googleLogin("google-owner", "owner@example.com")).getStatusCode());

        HttpResponse resp = ac.handleGoogleLogin(googleLogin("google-owner", "owner@example.com"));

        assertEquals(200, resp.getStatusCode());
        assertEquals(1, users.count());
    }

    // --- /auth/config tells the login page whether to show "Register" ---

    @Test
    void authConfigReportsRegistrationState() {
        AuthController closed = controller(false);
        assertTrue(configSaysRegistrationOpen(closed), "open while no users exist (bootstrap)");
        closed.handleRegister(post("/auth/register", credentials("owner")));
        assertFalse(configSaysRegistrationOpen(closed));

        assertTrue(configSaysRegistrationOpen(controller(true)));
    }
}
