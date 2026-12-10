package com.bookshelf.framework.http;

import com.bookshelf.domain.port.out.TokenService;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

public class AuthMiddleware {

    private final TokenService tokenService;
    private final Set<String> publicGetPaths;
    private final Set<String> publicPostPaths;
    private final Set<String> protectedGetPrefixes;
    private final Map<String, byte[]> apiKeysByPath;
    private final Set<Pattern> publicGetPatterns;

    public AuthMiddleware(TokenService tokenService,
                          Set<String> publicGetPaths,
                          Set<String> publicPostPaths,
                          Set<String> protectedGetPrefixes) {
        this(tokenService, publicGetPaths, publicPostPaths, protectedGetPrefixes, Map.of());
    }

    /**
     * @param apiKeysByPath static bearer keys that are accepted (in addition to a valid JWT)
     *        on exactly the given path, e.g. {@code /mcp -> MCP_API_KEY}. A key never grants
     *        access to any other path.
     */
    public AuthMiddleware(TokenService tokenService,
                          Set<String> publicGetPaths,
                          Set<String> publicPostPaths,
                          Set<String> protectedGetPrefixes,
                          Map<String, String> apiKeysByPath) {
        this(tokenService, publicGetPaths, publicPostPaths, protectedGetPrefixes, apiKeysByPath, Set.of());
    }

    /**
     * @param publicGetPatterns GET paths matching any of these (whole path) are public even
     *        under a protected prefix, e.g. cover images, which {@code <img>} tags load without
     *        an Authorization header.
     */
    public AuthMiddleware(TokenService tokenService,
                          Set<String> publicGetPaths,
                          Set<String> publicPostPaths,
                          Set<String> protectedGetPrefixes,
                          Map<String, String> apiKeysByPath,
                          Set<Pattern> publicGetPatterns) {
        this.publicGetPatterns = publicGetPatterns;
        this.tokenService = tokenService;
        this.publicGetPaths = publicGetPaths;
        this.publicPostPaths = publicPostPaths;
        this.protectedGetPrefixes = protectedGetPrefixes;
        this.apiKeysByPath = new java.util.HashMap<>();
        apiKeysByPath.forEach((path, key) -> {
            if (key != null && !key.isEmpty()) {
                this.apiKeysByPath.put(path, key.getBytes(StandardCharsets.UTF_8));
            }
        });
    }

    /** Bearer token (API clients) or, failing that, the session cookie (browsers). */
    public Optional<UUID> authenticate(HttpRequest request) {
        String authHeader = request.getHeaders().get("authorization");
        String token;
        if (authHeader != null && authHeader.startsWith("Bearer ")) {
            token = authHeader.substring(7);
        } else {
            token = SessionCookie.read(request);
        }
        if (token == null) return Optional.empty();
        return Optional.ofNullable(tokenService.validateToken(token));
    }

    /**
     * Returns null if the request is authorized (public route or valid token).
     * Returns an error HttpResponse if auth fails.
     */
    public HttpResponse enforceAuth(HttpRequest request) {
        if (isCrossSiteWrite(request)) {
            return HttpResponse.forbidden("cross-origin request blocked");
        }
        if (isPublicRoute(request.getMethod(), request.getPath())) {
            return null;
        }
        if (hasValidApiKey(request)) {
            return null;
        }
        Optional<UUID> userId = authenticate(request);
        if (userId.isEmpty()) {
            return HttpResponse.unauthorized("authentication required");
        }
        request.setUserId(userId.get());
        return null;
    }

    /**
     * CSRF defence in depth for cookie sessions (on top of {@code SameSite=Strict}). For any
     * method other than GET/HEAD:
     * <ul>
     *   <li>an {@code Origin} header, if sent, must name this server's host — this also stops
     *       cross-site login/logout forms;</li>
     *   <li>a request that relies on the session cookie (no bearer token) must prove it is
     *       same-origin via {@code Origin} or, for older browsers, {@code Referer}.</li>
     * </ul>
     * Non-browser clients (curl, MCP) send neither header and authenticate with a bearer
     * token, so they are unaffected. The host may be matched against {@code X-Forwarded-Host}
     * for reverse proxies that rewrite {@code Host}; a cross-site page can't set that header
     * without a CORS preflight, which this server never approves.
     */
    static boolean isCrossSiteWrite(HttpRequest request) {
        String method = request.getMethod();
        if ("GET".equalsIgnoreCase(method) || "HEAD".equalsIgnoreCase(method)) return false;
        String origin = request.getHeaders().get("origin");
        if (origin != null) return !matchesOwnHost(origin, request);
        String authHeader = request.getHeaders().get("authorization");
        boolean usesCookie = (authHeader == null || !authHeader.startsWith("Bearer "))
            && SessionCookie.read(request) != null;
        if (!usesCookie) return false;
        String referer = request.getHeaders().get("referer");
        return referer == null || !matchesOwnHost(referer, request);
    }

    /** True if the URL's host[:port] equals the request's Host (or X-Forwarded-Host). */
    private static boolean matchesOwnHost(String url, HttpRequest request) {
        int schemeEnd = url.indexOf("://");
        if (schemeEnd < 0) return false; // includes Origin: null
        String scheme = url.substring(0, schemeEnd).toLowerCase();
        if (!scheme.equals("http") && !scheme.equals("https")) return false;
        String rest = url.substring(schemeEnd + 3);
        int slash = rest.indexOf('/');
        String authority = (slash < 0 ? rest : rest.substring(0, slash)).toLowerCase();
        if (authority.isEmpty() || authority.contains("@")) return false;
        for (String header : new String[] {"host", "x-forwarded-host"}) {
            String host = request.getHeaders().get(header);
            if (host == null) continue;
            String h = host.trim().toLowerCase();
            if (h.equals(authority) || withoutDefaultPort(h, scheme).equals(withoutDefaultPort(authority, scheme))) {
                return true;
            }
        }
        return false;
    }

    private static String withoutDefaultPort(String authority, String scheme) {
        String suffix = scheme.equals("https") ? ":443" : ":80";
        return authority.endsWith(suffix) ? authority.substring(0, authority.length() - suffix.length()) : authority;
    }

    private boolean hasValidApiKey(HttpRequest request) {
        byte[] expected = apiKeysByPath.get(request.getPath());
        if (expected == null) return false;
        String authHeader = request.getHeaders().get("authorization");
        if (authHeader == null || !authHeader.startsWith("Bearer ")) return false;
        byte[] presented = authHeader.substring(7).getBytes(StandardCharsets.UTF_8);
        return MessageDigest.isEqual(expected, presented);
    }

    /**
     * Matches frontend asset paths: {@code /} or a path whose last segment has a file
     * extension, e.g. {@code /app.js}, {@code /lib/zbar-wasm.js}. Segments may not start
     * with '.', so {@code ..} and dotfiles never match.
     */
    private static final Pattern STATIC_ASSET_PATH =
        Pattern.compile("/|(/[A-Za-z0-9_-][A-Za-z0-9._-]*)*/[A-Za-z0-9_-][A-Za-z0-9._-]*\\.[A-Za-z0-9]+");

    static boolean isStaticAssetPath(String path) {
        return STATIC_ASSET_PATH.matcher(path).matches();
    }

    /**
     * Deny by default. A GET is public only if it is listed in {@code publicGetPaths}, matches a
     * {@code publicGetPatterns} entry, or looks like a static asset outside the protected API
     * prefixes. A newly added GET route (e.g. {@code /stats}) is therefore protected unless it is
     * explicitly made public.
     */
    public boolean isPublicRoute(String method, String path) {
        if ("GET".equalsIgnoreCase(method)) {
            if (publicGetPaths.contains(path)) return true;
            for (Pattern pattern : publicGetPatterns) {
                if (pattern.matcher(path).matches()) return true;
            }
            for (String prefix : protectedGetPrefixes) {
                if (path.startsWith(prefix)) return false;
            }
            return isStaticAssetPath(path);
        }
        if ("POST".equalsIgnoreCase(method)) {
            return publicPostPaths.contains(path);
        }
        return false;
    }
}
