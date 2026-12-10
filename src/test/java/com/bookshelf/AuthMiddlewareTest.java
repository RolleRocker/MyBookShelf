package com.bookshelf;

import static org.junit.jupiter.api.Assertions.*;

import com.bookshelf.adapter.out.auth.JwtUtil;
import com.bookshelf.framework.http.AuthMiddleware;
import com.bookshelf.framework.http.HttpRequest;
import com.bookshelf.framework.http.HttpResponse;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for the production auth configuration ({@link App#createAuthMiddleware}),
 * focusing on which routes are public and on the optional MCP API key.
 */
public class AuthMiddlewareTest {

    private static final String MCP_KEY = "mcp-key-0123456789abcdef0123456789abcdef";
    private final JwtUtil jwtUtil = new JwtUtil("test-secret");

    private static HttpRequest request(String method, String path, String authHeader) {
        Map<String, String> headers = new HashMap<>();
        if (authHeader != null) headers.put("authorization", authHeader);
        return new HttpRequest(method, path, new HashMap<>(), headers, null);
    }

    private static boolean allowed(AuthMiddleware mw, String method, String path, String authHeader) {
        return mw.enforceAuth(request(method, path, authHeader)) == null;
    }

    // --- Public route configuration ---

    @Test
    void mcpIsNotAPublicRoute() {
        AuthMiddleware mw = App.createAuthMiddleware(jwtUtil, null);
        assertFalse(mw.isPublicRoute("POST", "/mcp"));
        assertFalse(mw.isPublicRoute("GET", "/mcp"));
    }

    @Test
    void authEndpointsAndHealthStayPublic() {
        AuthMiddleware mw = App.createAuthMiddleware(jwtUtil, null);
        assertTrue(mw.isPublicRoute("POST", "/auth/register"));
        assertTrue(mw.isPublicRoute("POST", "/auth/login"));
        assertTrue(mw.isPublicRoute("POST", "/auth/google"));
        assertTrue(mw.isPublicRoute("GET", "/auth/config"));
        assertTrue(mw.isPublicRoute("GET", "/health"));
        assertTrue(mw.isPublicRoute("GET", "/login.html"));
        assertTrue(mw.isPublicRoute("GET", "/login.js"));
    }

    @Test
    void unauthenticatedMcpCallGets401() {
        AuthMiddleware mw = App.createAuthMiddleware(jwtUtil, null);
        HttpResponse resp = mw.enforceAuth(request("POST", "/mcp", null));
        assertNotNull(resp);
        assertEquals(401, resp.getStatusCode());
    }

    @Test
    void validJwtAllowsMcpAndSetsUserId() {
        AuthMiddleware mw = App.createAuthMiddleware(jwtUtil, null);
        UUID userId = UUID.randomUUID();
        HttpRequest req = request("POST", "/mcp", "Bearer " + jwtUtil.createToken(userId, "alice"));
        assertNull(mw.enforceAuth(req));
        assertEquals(userId, req.getUserId());
    }

    // --- MCP API key ---

    @Test
    void apiKeyNotConfiguredMeansNoKeyIsAccepted() {
        AuthMiddleware mw = App.createAuthMiddleware(jwtUtil, null);
        assertFalse(allowed(mw, "POST", "/mcp", "Bearer " + MCP_KEY));
    }

    @Test
    void emptyApiKeyIsTreatedAsNotConfigured() {
        AuthMiddleware mw = App.createAuthMiddleware(jwtUtil, "");
        assertFalse(allowed(mw, "POST", "/mcp", "Bearer "));
        assertFalse(allowed(mw, "POST", "/mcp", "Bearer"));
    }

    @Test
    void configuredApiKeyAllowsMcp() {
        AuthMiddleware mw = App.createAuthMiddleware(jwtUtil, MCP_KEY);
        assertTrue(allowed(mw, "POST", "/mcp", "Bearer " + MCP_KEY));
    }

    @Test
    void jwtStillWorksOnMcpWhenApiKeyConfigured() {
        AuthMiddleware mw = App.createAuthMiddleware(jwtUtil, MCP_KEY);
        String jwt = jwtUtil.createToken(UUID.randomUUID(), "alice");
        assertTrue(allowed(mw, "POST", "/mcp", "Bearer " + jwt));
    }

    @Test
    void wrongApiKeyIsRejected() {
        AuthMiddleware mw = App.createAuthMiddleware(jwtUtil, MCP_KEY);
        assertFalse(allowed(mw, "POST", "/mcp", "Bearer wrong-key"));
        assertFalse(allowed(mw, "POST", "/mcp", "Bearer " + MCP_KEY + "x"));
        assertFalse(allowed(mw, "POST", "/mcp", "Bearer " + MCP_KEY.substring(1)));
        assertFalse(allowed(mw, "POST", "/mcp", MCP_KEY), "key without 'Bearer ' prefix");
        assertFalse(allowed(mw, "POST", "/mcp", null));
    }

    @Test
    void apiKeyDoesNotGrantAccessToOtherRoutes() {
        AuthMiddleware mw = App.createAuthMiddleware(jwtUtil, MCP_KEY);
        String auth = "Bearer " + MCP_KEY;
        assertFalse(allowed(mw, "GET", "/books", auth));
        assertFalse(allowed(mw, "POST", "/books", auth));
        assertFalse(allowed(mw, "DELETE", "/books/" + UUID.randomUUID(), auth));
        assertFalse(allowed(mw, "GET", "/books/export", auth));
        assertFalse(allowed(mw, "GET", "/shelves", auth));
        assertFalse(allowed(mw, "PUT", "/goals/2026", auth));
        assertFalse(allowed(mw, "POST", "/mcp/", auth), "exact path match only");
    }

    // --- Cover images (loaded by <img> tags, which can't send a token) ---

    @Test
    void coverImagesArePublic() {
        AuthMiddleware mw = App.createAuthMiddleware(jwtUtil, null);
        assertTrue(mw.isPublicRoute("GET", "/books/" + UUID.randomUUID() + "/cover"));
        assertTrue(mw.isPublicRoute("GET", "/books/" + UUID.randomUUID().toString().toUpperCase() + "/cover"));
    }

    @Test
    void onlyTheExactCoverShapeIsPublic() {
        AuthMiddleware mw = App.createAuthMiddleware(jwtUtil, null);
        String id = UUID.randomUUID().toString();
        assertFalse(mw.isPublicRoute("GET", "/books/" + id), "book details stay protected");
        assertFalse(mw.isPublicRoute("GET", "/books"));
        assertFalse(mw.isPublicRoute("GET", "/books/" + id + "/cover/extra"));
        assertFalse(mw.isPublicRoute("GET", "/books/" + id + "/coverx"));
        assertFalse(mw.isPublicRoute("GET", "/books/export/cover"));
        assertFalse(mw.isPublicRoute("GET", "/books/not-a-uuid/cover"));
        assertFalse(mw.isPublicRoute("GET", "/books/../books/" + id + "/cover"));
    }

    @Test
    void coverPathIsPublicForGetOnly() {
        AuthMiddleware mw = App.createAuthMiddleware(jwtUtil, null);
        String path = "/books/" + UUID.randomUUID() + "/cover";
        assertFalse(mw.isPublicRoute("POST", path));
        assertFalse(mw.isPublicRoute("PUT", path));
        assertFalse(mw.isPublicRoute("DELETE", path));
    }
}
