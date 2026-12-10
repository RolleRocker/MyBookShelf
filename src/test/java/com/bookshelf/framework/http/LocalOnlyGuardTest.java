package com.bookshelf.framework.http;

import static org.junit.jupiter.api.Assertions.*;

import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

class LocalOnlyGuardTest {

    private final LocalOnlyGuard guard = new LocalOnlyGuard();

    private Integer status(String method, String host, String origin) {
        Map<String, String> headers = new HashMap<>();
        if (host != null) headers.put("host", host);
        if (origin != null) headers.put("origin", origin);
        HttpResponse resp = guard.check(new HttpRequest(method, "/books", new HashMap<>(), headers, null));
        return resp == null ? null : resp.getStatusCode();
    }

    @Test
    void loopbackHostsAreAccepted() {
        for (String host : new String[] {"localhost", "localhost:8080", "LOCALHOST:8080",
                "127.0.0.1", "127.0.0.1:8080", "[::1]", "[::1]:8080"}) {
            assertTrue(LocalOnlyGuard.isLoopbackHost(host), host);
        }
    }

    @Test
    void nonLoopbackOrMalformedHostsAreRejected() {
        for (String host : new String[] {"", "evil.example", "evil.example:8080", "localhost.evil.example",
                "evil.localhost", "127.0.0.1.nip.io", "127.0.0.2", "0.0.0.0", "192.168.1.10:8080",
                "localhost:", "localhost:80a", "localhost:123456", "[::1", "[::1]x", "[::2]:8080",
                "localhost@evil.example"}) {
            assertFalse(LocalOnlyGuard.isLoopbackHost(host), host);
        }
    }

    @Test
    void missingHostIsRejected() {
        assertEquals(403, status("GET", null, null));
    }

    @Test
    void originMustMatchHostExactly() {
        assertNull(status("POST", "localhost:8080", "http://localhost:8080"));
        assertNull(status("POST", "localhost:8080", null));
        assertEquals(403, status("POST", "localhost:8080", "http://localhost:3000"));
        assertEquals(403, status("POST", "localhost:8080", "http://127.0.0.1:8080"));
        assertEquals(403, status("POST", "localhost:8080", "https://localhost:8080"));
        assertEquals(403, status("POST", "localhost:8080", "https://evil.example"));
        assertEquals(403, status("POST", "localhost:8080", "null"), "sandboxed iframes / file:// send Origin: null");
    }
}
