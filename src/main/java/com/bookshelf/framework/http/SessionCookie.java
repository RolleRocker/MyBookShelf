package com.bookshelf.framework.http;

/**
 * The browser session lives in an HttpOnly cookie, so page JavaScript (and therefore any
 * XSS) can't read the token. {@code SameSite=Strict} keeps browsers from attaching it to
 * cross-site requests; {@link AuthMiddleware} additionally checks Origin on state-changing
 * cookie-authenticated requests.
 */
public final class SessionCookie {

    public static final String NAME = "bookshelf_session";

    private SessionCookie() {}

    /** {@code Set-Cookie} value that stores {@code token} for {@code maxAgeSeconds}. */
    public static String set(String token, long maxAgeSeconds, HttpRequest request) {
        return NAME + "=" + token + "; Max-Age=" + maxAgeSeconds + attributes(request);
    }

    /** {@code Set-Cookie} value that deletes the cookie. */
    public static String clear(HttpRequest request) {
        return NAME + "=; Max-Age=0" + attributes(request);
    }

    private static String attributes(HttpRequest request) {
        return "; Path=/; HttpOnly; SameSite=Strict" + (isHttps(request) ? "; Secure" : "");
    }

    /**
     * The server speaks plain HTTP; HTTPS means a TLS-terminating proxy in front of it. A
     * spoofed header can only add {@code Secure}, which merely stops the cookie working
     * over plain HTTP for whoever spoofed it.
     */
    static boolean isHttps(HttpRequest request) {
        String proto = request.getHeaders().get("x-forwarded-proto");
        return proto != null && proto.trim().equalsIgnoreCase("https");
    }

    /** The session token from the request's {@code Cookie} header, or null. */
    public static String read(HttpRequest request) {
        String header = request.getHeaders().get("cookie");
        if (header == null) return null;
        for (String part : header.split(";")) {
            String p = part.trim();
            if (p.startsWith(NAME + "=")) {
                String value = p.substring(NAME.length() + 1).trim();
                return value.isEmpty() ? null : value;
            }
        }
        return null;
    }
}
