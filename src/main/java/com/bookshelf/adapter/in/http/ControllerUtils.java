package com.bookshelf.adapter.in.http;

import com.bookshelf.framework.http.HttpRequest;
import com.bookshelf.framework.http.HttpResponse;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonSyntaxException;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.Map;
import java.util.UUID;

final class ControllerUtils {

    private ControllerUtils() {}

    static UUID parseUuid(String value) {
        if (value == null) return null;
        try {
            return UUID.fromString(value);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    static JsonObject parseJsonBody(String body) {
        if (body == null) return null;
        try {
            JsonElement parsed = JsonParser.parseString(body);
            return parsed.isJsonObject() ? parsed.getAsJsonObject() : null;
        } catch (JsonSyntaxException e) {
            return null;
        }
    }

    /**
     * A cover image the browser may keep but must check before each use ({@code no-cache}): 304
     * without the bytes while the cover is unchanged, 200 as soon as it has been replaced.
     */
    static HttpResponse coverResponse(HttpRequest request, byte[] cover) {
        String etag = "\"" + sha256Hex(cover) + "\"";
        HttpResponse response = matchesEtag(request.getHeaders().get("if-none-match"), etag)
            ? HttpResponse.notModified(new HashMap<>())
            : HttpResponse.binary(cover, "image/jpeg");
        response.getHeaders().putAll(Map.of("ETag", etag, "Cache-Control", "no-cache"));
        return response;
    }

    /** If-None-Match: {@code *} or a comma-separated list of tags, each optionally weak ({@code W/}). */
    private static boolean matchesEtag(String ifNoneMatch, String etag) {
        if (ifNoneMatch == null) return false;
        for (String candidate : ifNoneMatch.split(",")) {
            String tag = candidate.trim();
            if (tag.startsWith("W/")) tag = tag.substring(2);
            if (tag.equals("*") || tag.equals(etag)) return true;
        }
        return false;
    }

    private static String sha256Hex(byte[] data) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is always available", e);
        }
    }

    static HttpResponse validateStringLength(String value, String fieldName, int maxLength) {
        if (value != null && value.length() > maxLength) {
            return HttpResponse.badRequest(fieldName + " exceeds maximum length of " + maxLength);
        }
        return null;
    }
}
