package com.bookshelf.framework.http;

import static org.junit.jupiter.api.Assertions.*;

import java.util.HashMap;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

class RateLimiterTest {

    private final AtomicLong nanos = new AtomicLong(0);
    private final RateLimiter limiter = new RateLimiter(3, 60_000, Set.of("/auth/login"), nanos::get);

    private static HttpRequest post(String path) {
        return new HttpRequest("POST", path, new HashMap<>(), new HashMap<>(), "{}");
    }

    private void advanceMs(long ms) {
        nanos.addAndGet(ms * 1_000_000L);
    }

    @Test
    void allowsUpToTheLimitThenReturns429WithRetryAfter() {
        for (int i = 0; i < 3; i++) assertNull(limiter.check("1.2.3.4", post("/auth/login")), "attempt " + (i + 1));
        HttpResponse blocked = limiter.check("1.2.3.4", post("/auth/login"));
        assertNotNull(blocked);
        assertEquals(429, blocked.getStatusCode());
        assertEquals("60", blocked.getHeaders().get("Retry-After"));
    }

    @Test
    void retryAfterCountsDownWithinTheWindow() {
        for (int i = 0; i < 3; i++) limiter.check("1.2.3.4", post("/auth/login"));
        advanceMs(45_500);
        assertEquals("15", limiter.check("1.2.3.4", post("/auth/login")).getHeaders().get("Retry-After"));
    }

    @Test
    void windowResetsAfterItExpires() {
        for (int i = 0; i < 4; i++) limiter.check("1.2.3.4", post("/auth/login"));
        advanceMs(60_000);
        assertNull(limiter.check("1.2.3.4", post("/auth/login")));
    }

    @Test
    void clientsAreLimitedIndependently() {
        for (int i = 0; i < 4; i++) limiter.check("1.2.3.4", post("/auth/login"));
        assertNull(limiter.check("5.6.7.8", post("/auth/login")));
    }

    @Test
    void otherPathsAreNotLimited() {
        for (int i = 0; i < 10; i++) {
            assertNull(limiter.check("1.2.3.4", post("/books")));
            assertNull(limiter.check("1.2.3.4", post("/auth/login/extra")));
        }
    }

    @Test
    void forwardedForHeaderCannotBeUsedToDodgeTheLimit() {
        // The server keys on the TCP peer address; a spoofed header must not matter.
        for (int i = 0; i < 3; i++) limiter.check("1.2.3.4", post("/auth/login"));
        HttpRequest spoofed = post("/auth/login");
        spoofed.getHeaders().put("x-forwarded-for", "9.9.9." + 1);
        assertEquals(429, limiter.check("1.2.3.4", spoofed).getStatusCode());
    }

    @Test
    void trailingSlashVariantsShareTheLimit() {
        // Router ignores trailing slashes, so these all reach the login handler.
        limiter.check("1.2.3.4", post("/auth/login"));
        limiter.check("1.2.3.4", post("/auth/login/"));
        limiter.check("1.2.3.4", post("/auth/login//"));
        assertEquals(429, limiter.check("1.2.3.4", post("/auth/login/")).getStatusCode());
    }

    @Test
    void canonicalPathOnlyStripsTrailingSlashes() {
        assertEquals("/auth/login", RateLimiter.canonicalPath("/auth/login///"));
        assertEquals("/", RateLimiter.canonicalPath("/"));
        assertEquals("/", RateLimiter.canonicalPath("//"));
        assertEquals("//auth/login", RateLimiter.canonicalPath("//auth/login"));
    }

    @Test
    void ipv6ClientsAreGroupedBySlash64() {
        for (int i = 0; i < 3; i++) limiter.check("2001:db8:1:2:0:0:0:" + (i + 1), post("/auth/login"));
        assertEquals(429, limiter.check("2001:db8:1:2:aaaa:bbbb:cccc:dddd", post("/auth/login")).getStatusCode(),
            "rotating the interface identifier must not reset the limit");
        assertNull(limiter.check("2001:db8:1:3:0:0:0:1", post("/auth/login")), "a different /64 is a different client");
    }

    @Test
    void clientKeyNormalization() {
        assertEquals("1.2.3.4", RateLimiter.clientKey("1.2.3.4"));
        assertEquals(RateLimiter.clientKey("2001:db8:0:0:1:2:3:4"), RateLimiter.clientKey("2001:db8::ffff"));
        assertNotEquals(RateLimiter.clientKey("2001:db8:0:1::1"), RateLimiter.clientKey("2001:db8:0:2::1"));
        assertEquals(RateLimiter.clientKey("::1"), RateLimiter.clientKey("0:0:0:0:0:0:0:1"));
    }

    @Test
    void fullTableFailsOpenSoAttackersCannotLockEveryoneOut() {
        RateLimiter small = new RateLimiter(1, 60_000, Set.of("/auth/login"), nanos::get);
        for (int i = 0; i < RateLimiter.MAX_TRACKED_CLIENTS; i++) {
            small.check("10." + (i >> 16) + "." + ((i >> 8) & 255) + "." + (i & 255), post("/auth/login"));
        }
        // Table is full of attacker addresses: a new client (the owner) must still get in.
        assertNull(small.check("192.168.0.1", post("/auth/login")));
        assertNull(small.check("192.168.0.1", post("/auth/login")), "untracked while the table is full");
        // Clients already tracked are still limited.
        assertEquals(429, small.check("10.0.0.0", post("/auth/login")).getStatusCode());

        advanceMs(60_000); // expired windows are evicted; tracking resumes
        assertNull(small.check("192.168.0.1", post("/auth/login")));
        assertEquals(429, small.check("192.168.0.1", post("/auth/login")).getStatusCode());
    }
}
