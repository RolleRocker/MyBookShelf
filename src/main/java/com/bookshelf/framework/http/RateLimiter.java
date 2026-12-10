package com.bookshelf.framework.http;

import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;

/**
 * Fixed-window, per-client-IP request limit for a set of exact paths (any method).
 * Used to slow down password guessing on the login/registration endpoints.
 *
 * <p>The client IP is the TCP peer address; {@code X-Forwarded-For} is deliberately not
 * trusted, since anyone can send it.
 */
public class RateLimiter {

    private static final int CLEANUP_THRESHOLD = 10_000;

    private final int maxRequests;
    private final long windowNanos;
    private final Set<String> paths;
    private final LongSupplier nanoClock;
    private final Map<String, Window> windows = new ConcurrentHashMap<>();

    private static final class Window {
        final long start;
        int count;
        Window(long start) { this.start = start; }
    }

    public RateLimiter(int maxRequests, long windowMs, Set<String> paths) {
        this(maxRequests, windowMs, paths, System::nanoTime);
    }

    /** @param nanoClock injectable clock for tests */
    public RateLimiter(int maxRequests, long windowMs, Set<String> paths, LongSupplier nanoClock) {
        if (maxRequests < 1) throw new IllegalArgumentException("maxRequests must be >= 1");
        this.maxRequests = maxRequests;
        this.windowNanos = windowMs * 1_000_000L;
        this.paths = Set.copyOf(paths);
        this.nanoClock = nanoClock;
    }

    /** Returns null if the request may proceed, otherwise a 429 response. */
    public HttpResponse check(String clientIp, HttpRequest request) {
        if (!paths.contains(request.getPath())) return null;
        long now = nanoClock.getAsLong();
        if (windows.size() > CLEANUP_THRESHOLD) {
            windows.values().removeIf(w -> now - w.start >= windowNanos);
        }
        Window w = windows.compute(clientIp, (ip, existing) -> {
            Window win = (existing == null || now - existing.start >= windowNanos) ? new Window(now) : existing;
            win.count++;
            return win;
        });
        if (w.count <= maxRequests) return null;
        long retryAfterSec = Math.max(1, (w.start + windowNanos - now + 999_999_999L) / 1_000_000_000L);
        return HttpResponse.tooManyRequests("too many attempts, try again later", retryAfterSec);
    }
}
