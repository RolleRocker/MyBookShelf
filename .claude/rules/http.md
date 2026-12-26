---
paths:
  - "src/main/java/com/bookshelf/framework/http/**"
  - "src/main/java/com/bookshelf/adapter/in/http/**"
  - "src/main/java/com/bookshelf/adapter/out/enrichment/**"
  - "src/test/java/com/bookshelf/ContentSecurityPolicyTest.java"
---

# HTTP layer

## Error Responses

All errors return JSON: `{"error":"message"}`. Codes: `400` (validation), `401` (auth), `403` (registration closed, cross-origin write, dev mode: non-loopback `Host` or foreign `Origin`), `404` (not found), `405` (bad method), `408` (request read deadline), `409` (duplicate), `413` (body over 10 MB; over 5 MB for `POST /books/import`), `429` (auth rate limit, with `Retry-After`), `503` (too many connections).

## Routes worth knowing

Purchase suggestions: `GET /suggestions[?status=out|upcoming][&series=]`, `GET|PUT /series/books?name=` (name is a query param), `DELETE /series-books/{id}` (204), `GET /series-books/{id}/cover`. The router matches whole segments, so `/series` and `/series/books` are distinct. Cover images are public by exact pattern: `/books/{uuid}/cover` (`App.PUBLIC_COVER_PATH`) and `/series-books/{uuid}/cover` (`App.PUBLIC_SERIES_BOOK_COVER_PATH`). Both go through `ControllerUtils.coverResponse`: `ETag` (SHA-256 of the bytes) + `Cache-Control: no-cache`, and `304` without a body when `If-None-Match` matches.

## HTTP hardening

Security headers (X-Content-Type-Options, X-Frame-Options, CSP, Referrer-Policy). CSP (`ResponseWriter.CONTENT_SECURITY_POLICY`) forbids inline scripts and inline `on*=` handlers (frontend rules: `.claude/rules/frontend.md`). Request parser rejects Transfer-Encoding (prevents smuggling), conflicting Content-Length, unsupported HTTP versions, URIs > 8KB. CRLF sanitization on status text and headers. Slowloris: 64 worker threads, max 16 concurrent connections per client IP (extra get 503), and a 30 s deadline for reading the *whole* request (`DeadlineInputStream`; 408), not just per read. SSRF allowlist for image downloads (covers.openlibrary.org, books.google.com, archive.org, *.us.archive.org, m.media-amazon.com), checked on every redirect hop (max 3, followed by hand in `OpenLibraryClient`)
