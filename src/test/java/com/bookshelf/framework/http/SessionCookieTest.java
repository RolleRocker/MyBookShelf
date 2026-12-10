package com.bookshelf.framework.http;

import static org.junit.jupiter.api.Assertions.*;

import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

class SessionCookieTest {

    private static HttpRequest request(Map<String, String> headers) {
        return new HttpRequest("POST", "/auth/login", new HashMap<>(), new HashMap<>(headers), null);
    }

    @Test
    void setCookieIsHttpOnlyStrictAndSiteWide() {
        String c = SessionCookie.set("abc.def.ghi", 86400, request(Map.of()));
        assertTrue(c.startsWith(SessionCookie.NAME + "=abc.def.ghi;"), c);
        assertTrue(c.contains("; HttpOnly"), c);
        assertTrue(c.contains("; SameSite=Strict"), c);
        assertTrue(c.contains("; Path=/"), c);
        assertTrue(c.contains("; Max-Age=86400"), c);
        assertFalse(c.contains("Secure"), "plain HTTP must still work locally: " + c);
    }

    @Test
    void secureFlagBehindAnHttpsProxy() {
        assertTrue(SessionCookie.set("t", 1, request(Map.of("x-forwarded-proto", "https"))).contains("; Secure"));
        assertTrue(SessionCookie.clear(request(Map.of("x-forwarded-proto", "HTTPS"))).contains("; Secure"));
        assertFalse(SessionCookie.set("t", 1, request(Map.of("x-forwarded-proto", "http"))).contains("Secure"));
    }

    @Test
    void clearExpiresTheCookieWithTheSameAttributes() {
        String c = SessionCookie.clear(request(Map.of()));
        assertTrue(c.startsWith(SessionCookie.NAME + "=;"), c);
        assertTrue(c.contains("Max-Age=0") && c.contains("Path=/") && c.contains("HttpOnly"), c);
    }

    @Test
    void readFindsTheSessionAmongOtherCookies() {
        assertEquals("tok", SessionCookie.read(request(Map.of("cookie", "a=1; bookshelf_session=tok; b=2"))));
        assertEquals("tok", SessionCookie.read(request(Map.of("cookie", "bookshelf_session=tok"))));
        assertNull(SessionCookie.read(request(Map.of("cookie", "a=1; xbookshelf_session=tok"))));
        assertNull(SessionCookie.read(request(Map.of("cookie", "bookshelf_session="))));
        assertNull(SessionCookie.read(request(Map.of())));
    }
}
