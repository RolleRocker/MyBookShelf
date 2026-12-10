package com.bookshelf.framework.http;

import java.util.Locale;
import java.util.Set;

/**
 * Protects a server that runs without authentication (dev mode) from the user's own browser
 * being used against it. Binding to loopback is not enough: any website the user visits can
 * make the browser send requests to http://localhost.
 * <ul>
 *   <li><b>DNS rebinding:</b> an attacker domain re-resolved to 127.0.0.1 makes its page
 *       same-origin with this server, but the browser still sends {@code Host: attacker.example}.
 *       Only loopback host names are accepted.</li>
 *   <li><b>CSRF:</b> cross-site POSTs with "simple" content types need no CORS preflight.
 *       Browsers send {@code Origin} on those, so any Origin other than this server's own
 *       ({@code http://} + Host) is rejected. Requests without Origin (curl, MCP clients,
 *       same-origin GETs) are allowed.</li>
 * </ul>
 */
public class LocalOnlyGuard {

    private static final Set<String> LOOPBACK_HOSTS = Set.of("localhost", "127.0.0.1", "[::1]");

    /** Returns null if the request may proceed, otherwise a 403 response. */
    public HttpResponse check(HttpRequest request) {
        String host = request.getHeaders().get("host");
        if (host == null || !isLoopbackHost(host)) {
            return HttpResponse.forbidden("dev mode only accepts requests addressed to localhost");
        }
        String origin = request.getHeaders().get("origin");
        if (origin != null && !origin.equalsIgnoreCase("http://" + host)) {
            return HttpResponse.forbidden("cross-origin requests are not allowed in dev mode");
        }
        return null;
    }

    /** Accepts "localhost", "127.0.0.1", "[::1]", each optionally followed by ":port". */
    static boolean isLoopbackHost(String hostHeader) {
        String h = hostHeader.trim().toLowerCase(Locale.ROOT);
        String name;
        String port = null;
        if (h.startsWith("[")) {
            int close = h.indexOf(']');
            if (close < 0) return false;
            name = h.substring(0, close + 1);
            String rest = h.substring(close + 1);
            if (!rest.isEmpty()) {
                if (!rest.startsWith(":")) return false;
                port = rest.substring(1);
            }
        } else {
            int colon = h.indexOf(':');
            name = colon < 0 ? h : h.substring(0, colon);
            if (colon >= 0) port = h.substring(colon + 1);
        }
        if (!LOOPBACK_HOSTS.contains(name)) return false;
        return port == null || (!port.isEmpty() && port.length() <= 5 && port.chars().allMatch(Character::isDigit));
    }
}
