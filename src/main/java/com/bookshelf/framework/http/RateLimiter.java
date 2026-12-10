package com.bookshelf.framework.http;

import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.Arrays;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;

/**
 * Fixed-window, per-client-IP request limit for a set of exact paths (any method).
 * Used to slow down password guessing on the login/registration endpoints.
 *
 * <p>The client IP is the TCP peer address; {@code X-Forwarded-For} is deliberately not
 * trusted, since anyone can send it. IPv6 clients are grouped by /64, since a single host
 * usually controls a whole /64 and could otherwise rotate addresses to dodge the limit.
 * Paths are compared after stripping trailing slashes, the same way {@link Router} matches
 * them, so {@code /auth/login/} counts as {@code /auth/login}.
 */
public class RateLimiter {

    private static final int CLEANUP_THRESHOLD = 10_000;
    /** Default memory bound per tracking tier (see {@link #check}). */
    static final int MAX_TRACKED_CLIENTS = 100_000;
    /** Shared bucket for clients that fit in neither tier. */
    static final String OVERFLOW_KEY = "*";

    private final int maxRequests;
    private final long windowNanos;
    private final Set<String> paths;
    private final LongSupplier nanoClock;
    private final int maxTrackedClients;
    /** Tier 1: per address (IPv4) or /64 (IPv6). */
    private final Map<String, Window> windows = new ConcurrentHashMap<>();
    /** Tier 2, used only when tier 1 is full: per IPv4 /24 or IPv6 /48, plus the overflow bucket. */
    private final Map<String, Window> coarseWindows = new ConcurrentHashMap<>();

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
        this(maxRequests, windowMs, paths, nanoClock, MAX_TRACKED_CLIENTS);
    }

    RateLimiter(int maxRequests, long windowMs, Set<String> paths, LongSupplier nanoClock, int maxTrackedClients) {
        if (maxRequests < 1) throw new IllegalArgumentException("maxRequests must be >= 1");
        this.maxRequests = maxRequests;
        this.windowNanos = windowMs * 1_000_000L;
        this.paths = Set.copyOf(paths);
        this.nanoClock = nanoClock;
        this.maxTrackedClients = maxTrackedClients;
    }

    /**
     * Returns null if the request may proceed, otherwise a 429 response.
     *
     * <p>Memory is bounded without ever leaving a client unlimited and without letting an
     * attacker lock everyone out: clients are tracked per address (/64 for IPv6); when that
     * table is full, unknown clients are tracked per IPv4 /24 or IPv6 /48; when that is full
     * too, they share a single overflow bucket. Every tier enforces the same limit.
     */
    public HttpResponse check(String clientIp, HttpRequest request) {
        if (!paths.contains(canonicalPath(request.getPath()))) return null;
        long now = nanoClock.getAsLong();

        String key = clientKey(clientIp, false);
        Map<String, Window> tier = windows;
        if (!hasRoom(windows, key, now)) {
            tier = coarseWindows;
            key = clientKey(clientIp, true);
            if (!hasRoom(coarseWindows, key, now)) {
                key = OVERFLOW_KEY;
            }
        }

        Window w = tier.compute(key, (k, existing) -> {
            Window win = (existing == null || now - existing.start >= windowNanos) ? new Window(now) : existing;
            win.count++;
            return win;
        });
        if (w.count <= maxRequests) return null;
        long retryAfterSec = Math.max(1, (w.start + windowNanos - now + 999_999_999L) / 1_000_000_000L);
        return HttpResponse.tooManyRequests("too many attempts, try again later", retryAfterSec);
    }

    /** True if {@code key} is already tracked or the tier can take one more (after evicting expired windows). */
    private boolean hasRoom(Map<String, Window> tier, String key, long now) {
        if (tier.containsKey(key)) return true;
        if (tier.size() > Math.min(CLEANUP_THRESHOLD, maxTrackedClients / 2)) {
            tier.values().removeIf(w -> now - w.start >= windowNanos);
        }
        return tier.size() < maxTrackedClients;
    }

    /** Matches Router: trailing slashes are ignored. */
    static String canonicalPath(String path) {
        int end = path.length();
        while (end > 1 && path.charAt(end - 1) == '/') end--;
        return path.substring(0, end);
    }

    /** Fine key: IPv4 address or IPv6 /64. */
    static String clientKey(String clientIp) {
        return clientKey(clientIp, false);
    }

    /**
     * @param coarse false: IPv4 address / IPv6 /64. true: IPv4 /24 / IPv6 /48.
     */
    static String clientKey(String clientIp, boolean coarse) {
        try {
            // A literal address from the socket: no DNS lookup happens.
            InetAddress addr = InetAddress.getByName(clientIp);
            byte[] bytes = addr.getAddress();
            int prefixBytes;
            if (addr instanceof Inet6Address) {
                prefixBytes = coarse ? 6 : 8;
            } else {
                if (!coarse) return addr.getHostAddress();
                prefixBytes = 3;
            }
            byte[] masked = Arrays.copyOf(Arrays.copyOf(bytes, prefixBytes), bytes.length);
            return InetAddress.getByAddress(masked).getHostAddress() + "/" + (prefixBytes * 8);
        } catch (UnknownHostException e) {
            return clientIp;
        }
    }
}
