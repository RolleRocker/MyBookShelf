package com.bookshelf.framework.http;

import static org.junit.jupiter.api.Assertions.*;

import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** {@link AuthMiddleware#isCrossSiteWrite}: Origin/Referer checks for cookie sessions. */
class CsrfProtectionTest {

    private static final String COOKIE = SessionCookie.NAME + "=some.jwt.token";

    private static boolean blocked(String method, String... headerPairs) {
        Map<String, String> headers = new HashMap<>();
        headers.put("host", "localhost:8080");
        for (int i = 0; i < headerPairs.length; i += 2) {
            if (headerPairs[i + 1] == null) headers.remove(headerPairs[i]);
            else headers.put(headerPairs[i], headerPairs[i + 1]);
        }
        return AuthMiddleware.isCrossSiteWrite(new HttpRequest(method, "/books", new HashMap<>(), headers, "{}"));
    }

    @Test
    void readsAreNeverBlocked() {
        assertFalse(blocked("GET", "origin", "https://evil.example", "cookie", COOKIE));
        assertFalse(blocked("HEAD", "cookie", COOKIE));
    }

    @Test
    void sameOriginWritesAreAllowed() {
        for (String m : new String[] {"POST", "PUT", "DELETE"}) {
            assertFalse(blocked(m, "origin", "http://localhost:8080", "cookie", COOKIE), m);
        }
    }

    @Test
    void crossOriginWritesAreBlocked() {
        assertTrue(blocked("POST", "origin", "https://evil.example", "cookie", COOKIE));
        assertTrue(blocked("DELETE", "origin", "http://localhost:3000", "cookie", COOKIE), "other port = other origin");
        assertTrue(blocked("POST", "origin", "null", "cookie", COOKIE), "sandboxed iframe / file://");
        assertTrue(blocked("POST", "origin", "http://localhost:8080@evil.example", "cookie", COOKIE));
        assertTrue(blocked("POST", "origin", "ftp://localhost:8080", "cookie", COOKIE));
    }

    @Test
    void crossOriginLoginFormIsBlockedEvenWithoutCookie() {
        // Login CSRF: signing the victim into the attacker's account
        assertTrue(blocked("POST", "origin", "https://evil.example"));
    }

    @Test
    void cookieWritesMustProveTheirOrigin() {
        assertTrue(blocked("POST", "cookie", COOKIE), "no Origin and no Referer");
        assertFalse(blocked("POST", "cookie", COOKIE, "referer", "http://localhost:8080/index.html"));
        assertTrue(blocked("POST", "cookie", COOKIE, "referer", "https://evil.example/page"));
        assertTrue(blocked("POST", "cookie", COOKIE, "referer", "http://localhost:8080.evil.example/"));
    }

    @Test
    void nonBrowserClientsAreUnaffected() {
        assertFalse(blocked("POST", "authorization", "Bearer abc"), "MCP / curl with a token");
        assertFalse(blocked("POST", "authorization", "Bearer abc", "cookie", COOKIE), "bearer wins over cookie");
        assertFalse(blocked("POST"), "curl login without any cookie");
    }

    @Test
    void reverseProxiesAreSupported() {
        // TLS-terminating proxy: browser origin is https on the default port
        assertFalse(blocked("POST", "host", "books.example.com", "origin", "https://books.example.com", "cookie", COOKIE));
        assertFalse(blocked("POST", "host", "books.example.com:443", "origin", "https://books.example.com", "cookie", COOKIE));
        // Proxy that rewrites Host but forwards the original
        assertFalse(blocked("POST", "host", "app:8080", "x-forwarded-host", "books.example.com",
            "origin", "https://books.example.com", "cookie", COOKIE));
        assertTrue(blocked("POST", "host", "app:8080", "origin", "https://books.example.com", "cookie", COOKIE));
    }
}
