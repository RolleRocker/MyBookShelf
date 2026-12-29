# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

## Project Overview

A personal bookshelf REST API built from scratch in Java 17+ using only `java.net.ServerSocket` — no Spring, no Javalin, no frameworks. The HTTP layer, routing, request parsing, and response writing are all hand-built.

## Build & Run Commands

```bash
./gradlew runDev                 # Run with AUTH_DISABLED=true (no login, 127.0.0.1 only)
./gradlew integrationTest        # OpenLibraryTest only (live network)
docker compose -f docker-compose.yml -f docker-compose.dev.yml up --build -d  # Dev mode in Docker (no login, 127.0.0.1 only)
docker compose down              # Stop (the pgdata volume is external: even `down -v` keeps the books)
```

## Architecture

**Hexagonal architecture** (ports & adapters) under `com.bookshelf`: `domain/` (models, `port/out` interfaces, exceptions, `service/BookService`), `adapter/in` (http, mcp), `adapter/out` (persistence, enrichment, auth), `framework/http` (hand-built server). `InMemory*Repository` for tests, `Jdbc*Repository` for production.

### Dependency Rules
Enforced by `ArchitectureTest` (scans imports and inline fully-qualified names).
- **`domain`** depends on NOTHING — pure Java, no imports from adapter/framework
- **`adapter`** depends on `domain` (ports) and `framework` (HTTP types). `adapter/in` never uses `adapter/out` (and vice versa): go through a port
- **`framework`** depends on `domain` only for `AuthMiddleware` → `TokenService`
- **`App.java`** is the composition root — depends on all layers

## Data Model notes

- `Book.title`/`author` are optional when `isbn` is given (ISBN-only creation; DB allows `NULL`)
- `Book.format` (`AUDIOBOOK`/`EBOOK`/`PRINT`, or null), `series` (max 200, trimmed, blank→null), `seriesNumber` (0–9999, decimals allowed, e.g. 2.5)
- `Book.purchasedAt` (YYYY-MM-DD, not in the future, null = unknown/not bought). Filled from Audible purchase history; `GET /books?sort=purchased,desc` keeps undated books last; `/suggestions` groups carry `lastPurchasedAt`
- Audible imports use subject-tag conventions: `Narrator: <name>`, and `Audible Plus` for titles included with the membership but not bought (no `purchasedAt`). Cards with the `Audible Plus` tag get the violet `plus-title` style. Keep UI text and data in English
- Audible sync: `scripts/audible_sync.py` (usage and inputs in its docstring); the server must be in dev mode
- `Book.coverData` and `updatedAt` are `transient` — not serialized to JSON
- List queries (`findAll`, `findBy*`, except `findById`) leave `cover_data` out (`JdbcBookRepository.LIST_COLUMNS`) and set `Book.hasCover()`; read the bytes with `BookRepository.findCover`
- `BookRepository.update(id, book, fields)` writes only the named fields (property names; `coverData` = the cover) and returns the stored row, so a PUT never overwrites a concurrent edit or enrichment with stale values. Pass exactly the fields you changed

### `GET /books` behavior

Filter priority: `search` > `genre`/`subject` > base query. `readStatus`, `format` and `series` post-filter on top. `sort=series`: nulls last, then `seriesNumber`, then title. Sorting after filtering. Pagination last. Without `?page=`, response is a raw JSON array (backward-compatible). With `?page=`: `{"books":[...], "page":1, "size":20, "totalItems":42, "totalPages":3}`.

## Key Design Decisions

- **Book rules live in `BookService`** — validation, rating scale, status dates, when to enrich. Every inbound adapter (REST, CSV import) goes through it; controllers only parse input into a `Book`. `ShelfService` does the same for shelves (REST and MCP); reordering and deleting shelves are REST only. `GoalService` holds the reading-goal rules and the progress calculation
- **PUT = partial update** — only fields present are overwritten; missing fields unchanged; explicit `null` clears
- **Gson via `GsonFactory` singleton** — `serializeNulls()`, custom `Instant` serializer (ISO-8601). All controllers share this instance
- **Rating** — half-star scale 0.5–5.0 in 0.5 steps. Stored internally as Integer 0–10 (doubled). `0` = not rated (default, cannot be explicitly set). `rating`/`pageCount`/`readingProgress` use boxed `Integer` for nullable partial updates
- **Enrichment** — only fills `null` fields (never overwrites user data). On ISBN change via PUT, enriched fields are cleared before re-enrichment. `POST /books/re-enrich` queues all ISBN books with 3s rate-limit delays. Book enrichment and book covers share one background thread (`BookEnrichmentService`), so new books and cover changes wait during a re-enrich sweep (3+ s per ISBN book); known series books' covers have their own (`SeriesBookCoverService`)
- **Date auto-fill** — `READING` → auto-fills `startedAt`; `FINISHED`/`DNF` → auto-fills `finishedAt`; `WANT_TO_READ` → clears both
- **Reading goals** — progress computed from finished books using `finishedAt` (preferred) or `createdAt` (fallback). `onPace` differs for past/current/future years
- **Duplicate ISBNs allowed** — `findByIsbn` returns the oldest
- **Cover images** — stored as BYTEA in DB, not filesystem. Open Library returns 1x1 pixel placeholder for missing covers; detected via size < 1KB. `coverUrl` on POST is downloaded by enrichment; a changed `coverUrl` on PUT is downloaded by `BookEnricher.replaceCoverAsync` and replaces the cover only if the download works (allowlisted hosts only; a failure keeps the old cover)
- **Sorting/pagination** — in-memory in `BookController` (no SQL ORDER BY/LIMIT). Pagination uses in-memory slicing since sorting/post-filtering already happens in Java
- **Authentication** — deny by default: a new GET route is protected unless added to `App.createAuthMiddleware`. JWT, cookie sessions, CSRF, rate limiting and Google OAuth details: `.claude/rules/auth.md`
- **Series & purchase suggestions** — known series books (`series_book` table) are NOT `Book`s and never show in `/books`, stats or CSV. Cover download only via `BookMetadataFetcher.fetchCoverByUrl` (SSRF allowlist). Details: `.claude/rules/series.md`
- **CSV** — export/import carry `format,series,seriesNumber,purchasedAt` as the last four columns; older CSVs without them still import
- **Input validation** — length limits are the constants in `domain/service`. Whitespace-only title/author/shelf-name rejected via `isBlank()`. CSV export defends against formula injection (`=`, `@` prefixed with `'`)
- **HTTP hardening & error responses** — see `.claude/rules/http.md` (all errors are JSON `{"error":"message"}`)
- **DB schema** — Migrations use `IF NOT EXISTS` / `ADD COLUMN IF NOT EXISTS` (safe to re-run). DB uses `snake_case`, Java uses `camelCase`

## MCP Integration

`POST /mcp` (JSON-RPC 2.0, JWT or `MCP_API_KEY`) — details in `.claude/rules/mcp.md`. `.mcp.json` points at `http://127.0.0.1:8080/mcp`, not `localhost`: Docker publishes the port on IPv4 loopback only, and clients that try `::1` first get ECONNREFUSED.

## Environment Variables

Full table in `README.md`. `AUTH_DISABLED=true` = dev mode, no auth at all (HttpServer gets null AuthMiddleware + `LocalOnlyGuard`: loopback Host only, Origin must match); binds 127.0.0.1 unless `BIND_ADDRESS` is set.

## Testing

JUnit 5 with `java.net.HttpClient`. Each test class starts the server on a random port (`new ServerSocket(0)`) with in-memory repositories (no DB required). `JdbcFormatSeriesTest` runs the real migrations and Jdbc repositories against a Testcontainers `postgres:16-alpine` container (`@Testcontainers(disabledWithoutDocker = true)`: skipped, not failed, without Docker). `OpenLibraryTest` is live-network and excluded from the default run (`./gradlew integrationTest`). Frontend rules are enforced by static-scan tests: `FrontendAuthTest`, `FrontendUiTest`, `ContentSecurityPolicyTest`. `FrontendSortTest` cuts the sort functions out of `static/app.js`, runs them in Node against fixed data and checks every library and To buy sort option (skipped without Node); a new sort option needs a case there. The library sorts client-side in `getSortedBooks`, so a new sort field must be handled there as well as in `BookController`. `static/` is a declared input of the `test` task, so frontend changes re-run the tests.
