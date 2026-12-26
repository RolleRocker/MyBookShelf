package com.bookshelf.framework.http;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;

public class ResponseWriter {

    /**
     * No inline scripts or inline event handlers are allowed — all JS lives in static/*.js.
     * <ul>
     *   <li>{@code 'wasm-unsafe-eval'} lets the barcode scanner compile its WebAssembly
     *       (zbar-wasm) without permitting JS {@code eval}.</li>
     *   <li>The {@code accounts.google.com/gsi/} entries are the ones Google Identity Services
     *       documents as required for the Sign-in-with-Google button (script, iframe, XHR, stylesheet).</li>
     * </ul>
     */
    public static final String CONTENT_SECURITY_POLICY =
        "default-src 'self'; "
        + "script-src 'self' 'wasm-unsafe-eval' https://accounts.google.com/gsi/client; "
        + "style-src 'self' 'unsafe-inline' https://fonts.googleapis.com https://accounts.google.com/gsi/style; "
        + "font-src https://fonts.gstatic.com; "
        + "frame-src https://accounts.google.com/gsi/; "
        + "connect-src 'self' https://accounts.google.com/gsi/; "
        + "img-src 'self' data: blob:; "
        + "object-src 'none'; base-uri 'self'; form-action 'self'; frame-ancestors 'none'";

    public static void write(OutputStream output, HttpResponse response) throws IOException {
        StringBuilder sb = new StringBuilder();

        // Status line (sanitize status text against CRLF injection)
        String statusText = response.getStatusText().replaceAll("[\\r\\n]", "");
        sb.append("HTTP/1.1 ").append(response.getStatusCode())
          .append(" ").append(statusText).append("\r\n");

        // Body bytes — prefer rawBody (binary) over body (string)
        byte[] bodyBytes = null;
        if (response.getRawBody() != null) {
            bodyBytes = response.getRawBody();
        } else if (response.getBody() != null) {
            bodyBytes = response.getBody().getBytes(StandardCharsets.UTF_8);
        }

        // Build merged headers without mutating the response object.
        // Security headers go first, then response-specific headers override.
        Map<String, String> allHeaders = new LinkedHashMap<>();

        // Security headers (defaults)
        allHeaders.put("X-Content-Type-Options", "nosniff");
        allHeaders.put("X-Frame-Options", "DENY");
        allHeaders.put("Content-Security-Policy", CONTENT_SECURITY_POLICY);
        allHeaders.put("Referrer-Policy", "strict-origin-when-cross-origin");

        // Response-specific headers override security defaults
        if (response.getHeaders() != null) {
            allHeaders.putAll(response.getHeaders());
        }

        // Auto-set headers
        if (bodyBytes != null && !allHeaders.containsKey("Content-Type")) {
            allHeaders.put("Content-Type", "application/json; charset=utf-8");
        }
        if (bodyBytes != null) {
            allHeaders.put("Content-Length", String.valueOf(bodyBytes.length));
        } else if (response.getStatusCode() != 304) {
            // On a 304, Content-Length would describe the cached body, so "0" would be wrong
            allHeaders.put("Content-Length", "0");
        }
        allHeaders.put("Connection", "close");

        // Write headers (strip CR/LF as defense against header injection)
        for (var entry : allHeaders.entrySet()) {
            String key = entry.getKey().replaceAll("[\\r\\n]", "");
            String value = entry.getValue().replaceAll("[\\r\\n]", "");
            sb.append(key).append(": ").append(value).append("\r\n");
        }
        sb.append("\r\n");

        output.write(sb.toString().getBytes(StandardCharsets.UTF_8));

        // Write body
        if (bodyBytes != null) {
            output.write(bodyBytes);
        }

        output.flush();
    }
}
