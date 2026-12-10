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
    /**
     * Hard cap on tracked clients (memory bound). Beyond it, new clients are let through
     * untracked (fail open): this limiter slows guessing, it is not an access control.
     */
    static final int MAX_TRACKED_CLIENTS = 100_000;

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
        if (!paths.contains(canonicalPath(request.getPath()))) return null;
        String key = clientKey(clientIp);
        long now = nanoClock.getAsLong();
        if (windows.size() > CLEANUP_THRESHOLD) {
            windows.values().removeIf(w -> now - w.start >= windowNanos);
            if (windows.size() >= MAX_TRACKED_CLIENTS && !windows.containsKey(key)) {
                // Memory guard only: let the request through untracked. Refusing would let
                // anyone with enough addresses lock every new client (including the owner) out.
                return null;
            }
        }
        Window w = windows.compute(key, (ip, existing) -> {
            Window win = (existing == null || now - existing.start >= windowNanos) ? new Window(now) : existing;
            win.count++;
            return win;
        });
        if (w.count <= maxRequests) return null;
        long retryAfterSec = Math.max(1, (w.start + windowNanos - now + 999_999_999L) / 1_000_000_000L);
        return HttpResponse.tooManyRequests("too many attempts, try again later", retryAfterSec);
    }

    /** Matches Router: trailing slashes are ignored. */
    static String canonicalPath(String path) {
        int end = path.length();
        while (end > 1 && path.charAt(end - 1) == '/') end--;
        return path.substring(0, end);
    }

    /** IPv4: the address itself. IPv6: its /64 prefix. */
    static String clientKey(String clientIp) {
        if (clientIp.indexOf(':') < 0) return clientIp;
        try {
            // A literal address: no DNS lookup happens.
            InetAddress addr = InetAddress.getByName(clientIp);
            if (addr instanceof Inet6Address) {
                byte[] prefix = Arrays.copyOf(addr.getAddress(), 8);
                return InetAddress.getByAddress(Arrays.copyOf(prefix, 16)).getHostAddress() + "/64";
            }
            return addr.getHostAddress();
        } catch (UnknownHostException e) {
            return clientIp;
        }
    }
}
