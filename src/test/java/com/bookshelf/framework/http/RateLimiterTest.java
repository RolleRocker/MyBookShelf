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

    // --- Memory bound: tiers instead of fail-open or fail-closed ---

    /** Tiny tables so the tiers are reachable in a unit test. Limit 1 per window. */
    private final RateLimiter tiered = new RateLimiter(1, 60_000, Set.of("/auth/login"), nanos::get, 4);

    private void fillFineTier() {
        for (int i = 1; i <= 4; i++) assertNull(tiered.check("10.0.0." + i, post("/auth/login")));
    }

    @Test
    void whenFineTierIsFullNewClientsAreStillLimitedNotWaved() {
        fillFineTier();
        assertNull(tiered.check("192.168.1.10", post("/auth/login")));
        assertEquals(429, tiered.check("192.168.1.10", post("/auth/login")).getStatusCode(),
            "a client beyond the table must not get unlimited attempts");
    }

    @Test
    void whenFineTierIsFullUnrelatedNetworksAreNotLockedOut() {
        fillFineTier();
        assertNull(tiered.check("192.168.1.10", post("/auth/login")));
        tiered.check("192.168.1.10", post("/auth/login")); // attacker's /24 is now limited
        assertNull(tiered.check("172.16.5.5", post("/auth/login")), "the owner on another /24 still gets in");
    }

    @Test
    void coarseTierGroupsByNetwork() {
        fillFineTier();
        assertNull(tiered.check("192.168.1.10", post("/auth/login")));
        assertEquals(429, tiered.check("192.168.1.99", post("/auth/login")).getStatusCode(), "same /24");
        assertNull(tiered.check("2001:db8:1:2::1", post("/auth/login")));
        assertEquals(429, tiered.check("2001:db8:1:ffff::1", post("/auth/login")).getStatusCode(), "same IPv6 /48");
    }

    @Test
    void whenBothTiersAreFullClientsShareOneLimitedBucket() {
        fillFineTier();
        for (int i = 1; i <= 4; i++) tiered.check("192.168." + i + ".1", post("/auth/login"));
        assertNull(tiered.check("203.0.113.1", post("/auth/login")), "first overflow attempt allowed");
        assertEquals(429, tiered.check("198.51.100.1", post("/auth/login")).getStatusCode(),
            "overflow is shared and still limited");
    }

    @Test
    void trackedClientsKeepTheirOwnWindowWhenTablesAreFull() {
        fillFineTier();
        assertEquals(429, tiered.check("10.0.0.1", post("/auth/login")).getStatusCode());
    }

    @Test
    void expiredWindowsFreeRoomInTheFineTier() {
        fillFineTier();
        advanceMs(60_000);
        assertNull(tiered.check("192.168.1.10", post("/auth/login")));
        // Tracked per address again, so a neighbour in the same /24 is independent.
        assertNull(tiered.check("192.168.1.11", post("/auth/login")));
    }

    @Test
    void coarseKeys() {
        assertEquals("10.1.2.0/24", RateLimiter.clientKey("10.1.2.3", true));
        assertEquals(RateLimiter.clientKey("2001:db8:1:2::1", true), RateLimiter.clientKey("2001:db8:1:ffff::9", true));
        assertNotEquals(RateLimiter.clientKey("2001:db8:1::1", true), RateLimiter.clientKey("2001:db8:2::1", true));
    }
}
