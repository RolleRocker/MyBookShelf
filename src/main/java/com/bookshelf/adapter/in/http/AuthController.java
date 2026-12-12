package com.bookshelf.adapter.in.http;

import com.bookshelf.domain.exception.DuplicateUserException;
import com.bookshelf.domain.model.User;
import com.bookshelf.domain.model.GoogleIdentity;
import com.bookshelf.domain.port.out.GoogleIdentityVerifier;
import com.bookshelf.domain.port.out.PasswordHasher;
import com.bookshelf.domain.port.out.TokenService;
import com.bookshelf.domain.port.out.UserRepository;
import com.bookshelf.framework.http.HttpRequest;
import com.bookshelf.framework.http.HttpResponse;
import com.bookshelf.framework.http.SessionCookie;
import com.google.gson.Gson;
import com.google.gson.JsonObject;

import java.time.Instant;
import java.util.UUID;

public class AuthController {

    private static final int GOOGLE_SIGNUP_ATTEMPTS = 5;
    /** Matches the JWT lifetime (24 h). */
    private static final long SESSION_MAX_AGE_SECONDS = 24 * 60 * 60;

    private final UserRepository userRepository;
    private final TokenService tokenService;
    private final PasswordHasher passwordHasher;
    private final GoogleIdentityVerifier googleVerifier;
    private final String googleClientId;
    private final boolean registrationEnabled;
    private final boolean authRequired;
    private final Gson gson = new Gson();

    static final String REGISTRATION_CLOSED_MESSAGE = "registration is disabled";

    /** Convenience constructor with open registration (used by tests). */
    public AuthController(UserRepository userRepository, TokenService tokenService,
                          PasswordHasher passwordHasher) {
        this(userRepository, tokenService, passwordHasher, null, null, true);
    }

    /** Convenience constructor with open registration (used by tests). */
    public AuthController(UserRepository userRepository, TokenService tokenService,
                          PasswordHasher passwordHasher,
                          GoogleIdentityVerifier googleVerifier, String googleClientId) {
        this(userRepository, tokenService, passwordHasher, googleVerifier, googleClientId, true);
    }

    /**
     * @param registrationEnabled when false, new accounts (password or first-time Google sign-in)
     *        can only be created while the user table is empty, so the first user can bootstrap
     *        the instance and everyone after is refused. Existing users can always log in.
     */
    public AuthController(UserRepository userRepository, TokenService tokenService,
                          PasswordHasher passwordHasher,
                          GoogleIdentityVerifier googleVerifier, String googleClientId,
                          boolean registrationEnabled) {
        this(userRepository, tokenService, passwordHasher, googleVerifier, googleClientId,
            registrationEnabled, true);
    }

    /**
     * @param authRequired false when the server runs with AUTH_DISABLED (local dev mode);
     *        reported by {@code GET /auth/config} so the frontend can skip the login page.
     */
    public AuthController(UserRepository userRepository, TokenService tokenService,
                          PasswordHasher passwordHasher,
                          GoogleIdentityVerifier googleVerifier, String googleClientId,
                          boolean registrationEnabled, boolean authRequired) {
        this.authRequired = authRequired;
        this.userRepository = userRepository;
        this.tokenService = tokenService;
        this.passwordHasher = java.util.Objects.requireNonNull(passwordHasher);
        this.googleVerifier = googleVerifier;
        this.googleClientId = googleClientId;
        this.registrationEnabled = registrationEnabled;
    }

    /** True if a new account may be created right now. */
    boolean isRegistrationOpen() {
        return registrationEnabled || userRepository.count() == 0;
    }

    public HttpResponse handleRegister(HttpRequest request) {
        if (!isRegistrationOpen()) {
            return HttpResponse.forbidden(REGISTRATION_CLOSED_MESSAGE);
        }

        JsonObject body = ControllerUtils.parseJsonBody(request.getBody());
        if (body == null) return HttpResponse.badRequest("Invalid JSON");

        String username = body.has("username") && !body.get("username").isJsonNull()
            ? body.get("username").getAsString().trim() : null;
        String password = body.has("password") && !body.get("password").isJsonNull()
            ? body.get("password").getAsString() : null;

        if (username == null || username.isEmpty()) {
            return HttpResponse.badRequest("username is required");
        }
        if (username.length() < 3 || username.length() > 50) {
            return HttpResponse.badRequest("username must be 3-50 characters");
        }
        if (password == null || password.isEmpty()) {
            return HttpResponse.badRequest("password is required");
        }
        if (password.length() < 8) {
            return HttpResponse.badRequest("password must be at least 8 characters");
        }
        if (password.length() > 128) {
            return HttpResponse.badRequest("password must be at most 128 characters");
        }

        if (userRepository.findByUsername(username).isPresent()) {
            return HttpResponse.conflict("username already exists");
        }

        String salt = passwordHasher.newSalt();
        String hash = passwordHasher.hash(password, salt);

        User user = new User();
        user.setId(UUID.randomUUID());
        user.setUsername(username);
        user.setPasswordHash(hash);
        user.setSalt(salt);
        user.setCreatedAt(Instant.now());

        try {
            userRepository.save(user);
        } catch (DuplicateUserException e) {
            return HttpResponse.conflict("username already exists");
        }

        String token = tokenService.createToken(user.getId(), user.getUsername());
        return authSuccess(HttpResponse.created(buildAuthResponse(token, user)), token, request);
    }

    public HttpResponse handleLogin(HttpRequest request) {
        JsonObject body = ControllerUtils.parseJsonBody(request.getBody());
        if (body == null) return HttpResponse.badRequest("Invalid JSON");

        String username = body.has("username") && !body.get("username").isJsonNull()
            ? body.get("username").getAsString().trim() : null;
        String password = body.has("password") && !body.get("password").isJsonNull()
            ? body.get("password").getAsString() : null;

        if (username == null || username.isEmpty() || password == null || password.isEmpty()) {
            return HttpResponse.badRequest("username and password are required");
        }

        // Always run the (slow) hash, even for unknown users and Google-only accounts without a
        // password, so the response time and status don't reveal whether a username exists.
        User user = userRepository.findByUsername(username).orElse(null);
        boolean passwordOk = passwordHasher.matches(password,
            user == null ? null : user.getSalt(),
            user == null ? null : user.getPasswordHash());
        if (user == null || !passwordOk) {
            return HttpResponse.unauthorized("invalid username or password");
        }

        String token = tokenService.createToken(user.getId(), user.getUsername());
        return authSuccess(HttpResponse.ok(buildAuthResponse(token, user)), token, request);
    }

    public HttpResponse handleGoogleLogin(HttpRequest request) {
        if (googleVerifier == null) {
            return HttpResponse.badRequest("Google login is not configured");
        }

        JsonObject body = ControllerUtils.parseJsonBody(request.getBody());
        if (body == null) return HttpResponse.badRequest("Invalid JSON");

        String credential = body.has("credential") && !body.get("credential").isJsonNull()
            ? body.get("credential").getAsString() : null;
        if (credential == null || credential.isEmpty()) {
            return HttpResponse.badRequest("credential is required");
        }

        GoogleIdentity googleUser = googleVerifier.verify(credential);
        if (googleUser == null) {
            return HttpResponse.badRequest("invalid Google token");
        }

        // Look up existing user by Google ID
        var existingUser = userRepository.findByGoogleId(googleUser.sub());
        if (existingUser.isPresent()) {
            User user = existingUser.get();
            String token = tokenService.createToken(user.getId(), user.getUsername());
            return authSuccess(HttpResponse.ok(buildAuthResponse(token, user)), token, request);
        }

        // Create new user
        if (!isRegistrationOpen()) {
            return HttpResponse.forbidden(REGISTRATION_CLOSED_MESSAGE);
        }
        // deriveUsername checks then saves, so a concurrent sign-up can take the name (or, for a
        // double-submitted first login, the Google ID) in between. Retry with a fresh name, and
        // if the Google account now exists, just log in to it.
        for (int attempt = 0; attempt < GOOGLE_SIGNUP_ATTEMPTS; attempt++) {
            User user = new User();
            user.setId(UUID.randomUUID());
            user.setUsername(deriveUsername(googleUser.email(), googleUser.name()));
            user.setGoogleId(googleUser.sub());
            user.setEmail(googleUser.email());
            user.setCreatedAt(Instant.now());
            try {
                userRepository.save(user);
            } catch (DuplicateUserException e) {
                var created = userRepository.findByGoogleId(googleUser.sub());
                if (created.isPresent()) {
                    User existing = created.get();
                    String token = tokenService.createToken(existing.getId(), existing.getUsername());
                    return authSuccess(HttpResponse.ok(buildAuthResponse(token, existing)), token, request);
                }
                continue;
            }
            String token = tokenService.createToken(user.getId(), user.getUsername());
            return authSuccess(HttpResponse.created(buildAuthResponse(token, user)), token, request);
        }
        return HttpResponse.conflict("username already exists");
    }

    public HttpResponse handleGetAuthConfig(HttpRequest request) {
        JsonObject config = new JsonObject();
        if (googleClientId != null && !googleClientId.isEmpty()) {
            config.addProperty("googleClientId", googleClientId);
        } else {
            config.add("googleClientId", null);
        }
        config.addProperty("registrationOpen", isRegistrationOpen());
        config.addProperty("authRequired", authRequired);
        return HttpResponse.ok(gson.toJson(config));
    }

    private String deriveUsername(String email, String name) {
        String base = null;
        if (email != null && email.contains("@")) {
            base = email.substring(0, email.indexOf('@'));
        } else if (name != null && !name.isEmpty()) {
            base = name.toLowerCase().replace(' ', '.');
        }
        if (base == null || base.isEmpty()) {
            base = "user";
        }
        // Sanitize: keep alphanumeric, dots, underscores
        base = base.replaceAll("[^a-zA-Z0-9._]", "");
        if (base.length() > 45) base = base.substring(0, 45);
        if (base.length() < 3) base = base + "user";

        String candidate = base;
        int suffix = 2;
        while (userRepository.findByUsername(candidate).isPresent()) {
            candidate = base + suffix;
            suffix++;
        }
        return candidate;
    }

    /** Clears the session cookie. Public, so it works even after the token has expired. */
    public HttpResponse handleLogout(HttpRequest request) {
        HttpResponse resp = HttpResponse.noContent();
        resp.getHeaders().put("Set-Cookie", SessionCookie.clear(request));
        return resp;
    }

    /**
     * Browsers get the token as an HttpOnly cookie (unreadable by page scripts); it also stays
     * in the JSON body for API clients such as curl or MCP, which send it as a bearer token.
     */
    private HttpResponse authSuccess(HttpResponse response, String token, HttpRequest request) {
        response.getHeaders().put("Set-Cookie", SessionCookie.set(token, SESSION_MAX_AGE_SECONDS, request));
        return response;
    }

    private String buildAuthResponse(String token, User user) {
        JsonObject resp = new JsonObject();
        resp.addProperty("token", token);
        JsonObject userObj = new JsonObject();
        userObj.addProperty("id", user.getId().toString());
        userObj.addProperty("username", user.getUsername());
        resp.add("user", userObj);
        return gson.toJson(resp);
    }
}
