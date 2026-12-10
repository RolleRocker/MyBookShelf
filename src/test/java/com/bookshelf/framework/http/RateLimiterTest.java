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
}
