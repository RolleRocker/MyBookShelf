# Purchase Suggestions Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Per series, a hand- or Claude-filled list of known books (out or announced); a "To buy" panel shows the ones the user does not own, grouped by series, with covers; REST and MCP can read and write the lists.

**Architecture:** Hexagonal, as the rest of the app. New `series_book` table behind a `SeriesBookRepository` port (InMemory + Jdbc). `SeriesBookService` (domain) validates, upserts by `(series, number)`, and computes suggestions by comparing known books with the library. Covers are downloaded in the background by an `adapter/out/enrichment` class behind a `SeriesBookCoverLoader` port and served from the DB. `SeriesBookController` (REST) and four MCP tools sit on the service. Frontend: a "To buy" panel next to "Series".

**Tech Stack:** Java 17, hand-built HTTP server, PostgreSQL via JDBC, Gson, JUnit 5, Testcontainers, vanilla JS frontend.

**Spec:** `docs/superpowers/specs/2026-12-15-purchase-suggestions-design.md`

## Global Constraints

- `domain` imports nothing from `adapter`/`framework`; `adapter/in` never uses `adapter/out` (`ArchitectureTest`).
- PUT is a partial update: absent field unchanged, explicit `null` clears (except `number`, which identifies the row and is required).
- All errors are JSON `{"error":"message"}`; validation → 400, unknown series or id → 404.
- Migrations: `CREATE TABLE IF NOT EXISTS` / `CREATE ... INDEX IF NOT EXISTS` in `DatabaseConfig.runMigrations`.
- New routes stay protected by default; only the exact `/series-books/{uuid}/cover` shape becomes public, like `/books/{uuid}/cover`.
- Series identity: `Series.key(name)` = `name.trim().toLowerCase(Locale.ROOT)`. Series names travel as the `name` query parameter (the router does not decode path segments).
- Limits: `number` 0–9999 (decimals allowed), `title` 500, `releaseNote` 200, `url` 2048 and must start with `https://`, `coverUrl` 2048 and must start with `http://` or `https://`, `releaseDate` `YYYY-MM-DD`.
- Ownership: a known book is owned when a library book has the same `Series.key` and a `seriesNumber` equal to `number` (any format, any read status).
- Upcoming: `releaseDate` after today → upcoming; no date and a non-null `releaseNote` → upcoming; no date and no note → out.
- Anti-goal: known books never appear in `GET /books`, statistics, goals or CSV export.
- Frontend: no inline scripts or `on*=` handlers (CSP), `el.hidden` for show/hide, text via `textContent`/`escapeHtml`. All UI text in English. Store links open with `target="_blank" rel="noopener noreferrer"`.

## Review Focus

1. A book owned in another format, with a decimal number (2.5), or with the series typed in another case or with extra spaces must not be suggested. → `SeriesBookServiceTest.ownedBookIsNotSuggestedRegardlessOfFormatCaseAndDecimal` (Task 2).
2. Renaming a series through `PUT /series?name=` moves its known books; on a number clash the target's row wins. → `SeriesServiceTest.renameMovesKnownBooksAndTargetWinsOnClash` (Task 2).
3. Known books never leak into the library: `GET /books`, `GET /books/stats` and CSV export are unchanged. → `SuggestionsApiTest.knownBooksNeverAppearInBooksStatsOrCsv` (Task 3).
4. Series names with `/`, `&`, `%`, `'` round-trip through `GET/PUT /series/books?name=`. → `SuggestionsApiTest.seriesNameWithSpecialCharactersRoundTrips` (Task 3).
5. A `url` that is not `https://`, or a `coverUrl` with another scheme (`javascript:`, `file:`), is rejected before anything is stored. → `SeriesBookServiceTest.rejectsUnsafeUrls` (Task 2).

---

### Task 1: Known-book storage (model, port, InMemory, Jdbc, migration)

**Files:**
- Create: `src/main/java/com/bookshelf/domain/model/SeriesBook.java`
- Create: `src/main/java/com/bookshelf/domain/port/out/SeriesBookRepository.java`
- Create: `src/main/java/com/bookshelf/adapter/out/persistence/InMemorySeriesBookRepository.java`
- Create: `src/main/java/com/bookshelf/adapter/out/persistence/JdbcSeriesBookRepository.java`
- Modify: `src/main/java/com/bookshelf/adapter/out/persistence/DatabaseConfig.java` (migration after the `series` table block)
- Test: `src/test/java/com/bookshelf/adapter/out/persistence/JdbcSeriesBookTest.java` (same Testcontainers setup as `JdbcFormatSeriesTest`)
- Test: `src/test/java/com/bookshelf/adapter/out/persistence/InMemorySeriesBookRepositoryTest.java`

**Interfaces:**
- Produces: `SeriesBook` with `UUID id`, `String seriesName`, `double number`, `String title`, `LocalDate releaseDate`, `String releaseNote`, `String url`, `String coverUrl`, `boolean hasCover`, `Instant createdAt`, `Instant updatedAt`, getters/setters, and `String seriesKey()` returning `Series.key(seriesName)`.
- Produces: `interface SeriesBookRepository`:
  - `List<SeriesBook> findAll()`
  - `List<SeriesBook> findBySeries(String name)` (by key, ordered by number)
  - `Optional<SeriesBook> findById(UUID id)`
  - `Optional<SeriesBook> findBySeriesAndNumber(String name, double number)`
  - `SeriesBook save(SeriesBook b)` (insert when `id` is null, sets `id`/`createdAt`; otherwise update)
  - `boolean delete(UUID id)`
  - `Optional<byte[]> findCover(UUID id)`
  - `void saveCover(UUID id, byte[] data)` (null clears; sets `hasCover` accordingly)
  - `void renameSeries(String oldName, String newName)`: rows of the old key whose number already exists under the new key are deleted; the rest get the new key and `series_name = newName`. Same key (case change) only updates `series_name`.

- [ ] **Step 1: Write failing tests.** Same cases in both test classes:
  - `saveAssignsIdAndFindsBySeriesCaseInsensitively`: save `"Cradle"` #10, find with `" cradle "` → one row, number 10.0.
  - `uniquePerSeriesAndNumber` (Jdbc only): inserting a second row with the same key and number throws.
  - `decimalNumberRoundTrips`: 2.5 saved → 2.5 read.
  - `coverIsStoredSeparately`: `saveCover(id, bytes)` → `findCover` returns bytes, `findById(...).isHasCover()` true; `saveCover(id, null)` → empty and false.
  - `renameSeriesMovesRowsAndTargetWinsOnClash`: old "A" has #1 and #2, target "B" has #2 → after `renameSeries("A","B")`, "B" has #1 (moved, `seriesName` "B") and its own #2 (title unchanged), "A" has none.
  - `migrationIsRerunnable` (Jdbc only): run `DatabaseConfig` migrations twice without error.
- [ ] **Step 2: Run** `./gradlew test --tests "*SeriesBook*"` → compile FAIL.
- [ ] **Step 3: Implement.** Migration:
  ```sql
  CREATE TABLE IF NOT EXISTS series_book (
      id           UUID PRIMARY KEY,
      series_key   VARCHAR(200) NOT NULL,
      series_name  VARCHAR(200) NOT NULL,
      number       NUMERIC(6,2) NOT NULL,
      title        VARCHAR(500),
      release_date DATE,
      release_note VARCHAR(200),
      url          VARCHAR(2048),
      cover_url    VARCHAR(2048),
      cover_data   BYTEA,
      created_at   TIMESTAMP NOT NULL DEFAULT NOW(),
      updated_at   TIMESTAMP NOT NULL DEFAULT NOW()
  );
  CREATE UNIQUE INDEX IF NOT EXISTS idx_series_book_key_number ON series_book(series_key, number);
  ```
  Jdbc reads never select `cover_data` except in `findCover`; they select `cover_data IS NOT NULL AS has_cover`. `renameSeries` runs its delete and update in one transaction.
- [ ] **Step 4: Run** the same command → PASS (Jdbc tests skip without Docker; Docker runs here, so they must pass).
- [ ] **Step 5: Commit** `feat: storage for known books per series`

---

### Task 2: SeriesBookService and rename hook

**Files:**
- Create: `src/main/java/com/bookshelf/domain/port/out/SeriesBookCoverLoader.java`
- Create: `src/main/java/com/bookshelf/domain/model/SeriesBookView.java`
- Create: `src/main/java/com/bookshelf/domain/model/SuggestionGroup.java`
- Create: `src/main/java/com/bookshelf/domain/service/SeriesBookService.java`
- Modify: `src/main/java/com/bookshelf/domain/service/SeriesService.java` (new 3-arg constructor; rename hook)
- Test: `src/test/java/com/bookshelf/domain/service/SeriesBookServiceTest.java`
- Test: `src/test/java/com/bookshelf/domain/service/SeriesServiceTest.java` (one new test)

**Interfaces:**
- Consumes: Task 1's `SeriesBook`, `SeriesBookRepository`; existing `SeriesService.find(String)` (gives `SeriesOverview.name`, `statusText`).
- Produces:
  - `interface SeriesBookCoverLoader { void loadCoverAsync(UUID seriesBookId, String coverUrl); }`
  - `SeriesBookView` (public fields, serialized by Gson): `UUID id`, `String series`, `double number`, `String title`, `String releaseDate` (ISO or null), `String releaseNote`, `String url`, `boolean hasCover`, `boolean upcoming`, `boolean owned`.
  - `SuggestionGroup` (public fields): `String series`, `String author`, `String statusText`, `UUID coverBookId`, `int outCount`, `int upcomingCount`, `List<SeriesBookView> books`.
  - `SeriesBookService(BookRepository books, SeriesBookRepository repo, SeriesService series, SeriesBookCoverLoader covers /* nullable */, Clock clock)`:
    - `List<SuggestionGroup> suggestions(String status /* null|"out"|"upcoming" */, String seriesFilter /* nullable, exact series key */)`
    - `List<SeriesBookView> listForSeries(String name)` (all known books, `owned` set; `SeriesNotFoundException` if no library book has that series)
    - `SeriesBookView upsert(String seriesName, Map<String, Object> fields)`
    - `boolean delete(UUID id)`
    - `boolean deleteByNumber(String seriesName, double number)`
    - `Optional<byte[]> cover(UUID id)`
  - `SeriesService(BookRepository, SeriesRepository, SeriesBookRepository /* nullable */)`; the existing 2-arg constructor delegates with null.

- [ ] **Step 1: Write failing tests in `SeriesBookServiceTest`** (InMemory repositories, fixed `Clock` at 2026-12-15, a recording fake `SeriesBookCoverLoader`):
  - `upsertCreatesThenUpdatesSameNumber`: upsert "Cradle" #11 title "A", then #11 with only `releaseNote` → one row, title still "A".
  - `explicitNullClearsField`: upsert with `title: null` on an existing row → title null.
  - `upsertRequiresSeriesInLibrary`: unknown series → `SeriesNotFoundException`.
  - `upsertStoresLibraryDisplayName`: library has "Cradle", upsert with `" cradle "` → view `series` = "Cradle".
  - `numberIsRequiredAndInRange`: missing, -1, 10000, non-number → `BookValidationException`; 2.5 accepted.
  - `rejectsUnsafeUrls`: `url` "http://x", "javascript:alert(1)"; `coverUrl` "file:///etc/passwd", "javascript:x" → `BookValidationException`, and nothing stored.
  - `rejectsOverlongTextAndBadDate`: title 501, releaseNote 201, releaseDate "2026-13-01".
  - `coverUrlChangeTriggersLoadAndClearsOldCover`: new or changed `coverUrl` → loader called once with the id and url, stored cover cleared; same url again → not called.
  - `ownedBookIsNotSuggestedRegardlessOfFormatCaseAndDecimal`: library "Cradle" #2.5 (EBOOK, WANT_TO_READ) and " cradle " #3; known #2.5, #3, #4 → only #4 suggested.
  - `upcomingRules`: date 2026-12-16 → upcoming; 2026-12-15 → out; no date + note → upcoming; no date, no note → out.
  - `suggestionsGroupedAndOrdered`: series with an out book come before series with only upcoming books; within each, by name case-insensitively; books by number; `outCount`/`upcomingCount` correct; `status="out"` drops upcoming books and empty groups.
  - `groupHeaderFields`: `author` = most common author among the user's books in the series; `statusText` = `SeriesService.find(name).statusText`; `coverBookId` = the user's highest-numbered book in the series that has cover data (null if none).
  - `listForSeriesMarksOwned`.
- [ ] **Step 2: Add to `SeriesServiceTest`** `renameMovesKnownBooksAndTargetWinsOnClash`: library books in "A" and "B", known "A" #1, #2 and "B" #2 → `update("A", {name:"B"})` → known "B" #1 and B's original #2.
- [ ] **Step 3: Run** `./gradlew test --tests "*SeriesBookServiceTest" --tests "*SeriesServiceTest"` → FAIL.
- [ ] **Step 4: Implement.** Validate all fields before writing, as `SeriesService.update` does. Number equality uses `Math.abs(a - b) < 0.001`. In `SeriesService.update`, after `renameBooks`, call `seriesBooks.renameSeries(name, newName)` when the repo is non-null.
- [ ] **Step 5: Run** → PASS. **Commit** `feat: purchase suggestions service`

---

### Task 3: Cover loader, REST routes, wiring, docs

**Files:**
- Create: `src/main/java/com/bookshelf/adapter/out/enrichment/SeriesBookCoverService.java`
- Create: `src/main/java/com/bookshelf/adapter/in/http/SeriesBookController.java`
- Modify: `src/main/java/com/bookshelf/App.java` (wiring; `addSeriesBookRoutes`; public cover pattern)
- Modify: `CLAUDE.md`, `README.md`, `.claude/rules/http.md`
- Test: `src/test/java/com/bookshelf/SuggestionsApiTest.java` (setup like `SeriesApiTest`)
- Test: `src/test/java/com/bookshelf/adapter/out/enrichment/SeriesBookCoverServiceTest.java`

**Interfaces:**
- Consumes: Task 2's `SeriesBookService`, `SeriesBookCoverLoader`; existing `BookMetadataFetcher.fetchCoverByUrl`.
- Produces:
  - `SeriesBookCoverService implements SeriesBookCoverLoader` — constructor `(SeriesBookRepository repo, BookMetadataFetcher fetcher)`, single-thread executor, `shutdown()`. Applies the same "too small = placeholder" rule as `BookEnrichmentService` (read it and reuse its threshold); on null/placeholder stores nothing.
  - `App.addSeriesBookRoutes(Router, SeriesBookController)`:
    - `GET /suggestions[?status=out|upcoming]` → 200 `[SuggestionGroup]`; other status values → 400.
    - `GET /series/books?name=` → 200 `[SeriesBookView]`, 404 unknown series, 400 missing name.
    - `PUT /series/books?name=` → 200 `SeriesBookView`; body fields `number, title, releaseDate, releaseNote, url, coverUrl`.
    - `DELETE /series-books/{id}` → 204, 404 unknown.
    - `GET /series-books/{id}/cover` → `image/jpeg`, 404 when none.
  - `App.PUBLIC_SERIES_BOOK_COVER_PATH` (same regex shape as `PUBLIC_COVER_PATH`), added to the public set in `createAuthMiddleware`.

- [ ] **Step 1: Write failing tests in `SuggestionsApiTest`:**
  - `putThenGetSuggestions`, `getSeriesBooksMarksOwned`, `statusFilter`, `invalidStatusIs400`.
  - `seriesNameWithSpecialCharactersRoundTrips`: series `"Rock/Paper & 100% 'Scissors'"` via URL-encoded `name`.
  - `validationIs400AndUnknownSeriesIs404`, `deleteRemovesAndUnknownIs404`.
  - `routesRequireAuth`: `/suggestions`, `/series/books?name=x` without token → 401; `/series-books/{uuid}/cover` without token → 404 (public, no cover), not 401.
  - `knownBooksNeverAppearInBooksStatsOrCsv`: snapshot `GET /books`, `GET /books/stats`, CSV export; add known books; responses equal.
- [ ] **Step 2: `SeriesBookCoverServiceTest`**: fake fetcher returning 2 KB → stored; 100 bytes → not stored; null → not stored.
- [ ] **Step 3: Run** `./gradlew test --tests "*SuggestionsApiTest" --tests "*SeriesBookCoverServiceTest"` → FAIL.
- [ ] **Step 4: Implement.** Controller parses JSON into `Map<String,Object>` exactly as `SeriesController.handleUpdateSeries` (numbers stay `Number`). Check that the router keeps `/series` and `/series/books` apart; if it matches by prefix, register the longer path first. Wire in `App.main`: `JdbcSeriesBookRepository`, `SeriesBookCoverService(repo, openLibraryClient)`, `SeriesService` with the repo, `SeriesBookService(..., Clock.systemDefaultZone())`. Docs: CLAUDE.md "Key Design Decisions" gets one bullet on purchase suggestions (table, ownership rule, routes); README API list; `http.md` routes and the public cover path.
- [ ] **Step 5: Run** `./gradlew test` → all PASS (including `ArchitectureTest`). **Commit** `feat: purchase suggestions REST API and cover download`

---

### Task 4: MCP tools

**Files:**
- Modify: `src/main/java/com/bookshelf/adapter/in/mcp/McpToolHandler.java`, `McpController.java`, `App.java` (constructor arg)
- Modify: `.claude/rules/mcp.md`
- Test: `src/test/java/com/bookshelf/McpTest.java`

**Interfaces:**
- Consumes: `SeriesBookService`.
- Produces: `McpController(BookRepository, ShelfRepository, SeriesService, SeriesBookService)` (older constructors delegate with null). Tools:
  - `list_purchase_suggestions` — args `status` ("out"|"upcoming", optional), `series` (optional). Text, one block per series: `"<series> (<statusText>)"` then lines `"  #<number> <title> — out <date>|upcoming <date or note>"`. Empty → `"No purchase suggestions."`
  - `list_series_books` — arg `series` (required). Lines `"#<number> <title> — <date/note> [owned]"`.
  - `upsert_series_book` — `series`, `number` (number, required); optional `title`, `release_date`, `release_note`, `url`, `cover_url` (null clears). Returns the saved line.
  - `delete_series_book` — `series`, `number`. Returns `"Deleted #<n> from <series>."` or `"Not found."`
  - Validation and not-found messages come back as tool text, as `update_series` does.

- [ ] **Step 1: Failing tests in `McpTest`**: tools/list contains the four names; upsert then list_purchase_suggestions shows the book; owned book shows `[owned]` in list_series_books; delete removes; bad url returns the validation message; unknown series returns a not-found message.
- [ ] **Step 2: Run** `./gradlew test --tests "*McpTest"` → FAIL.
- [ ] **Step 3: Implement** (snake_case args mapped to camelCase fields, as `updateSeries` does).
- [ ] **Step 4: Run** `./gradlew test` → PASS. Update `mcp.md`. **Commit** `feat: MCP tools for purchase suggestions`

---

### Task 5: "To buy" panel in the frontend

**Files:**
- Modify: `static/index.html` (button, panel, dialog), `static/app.js`, `static/style.css`
- Test: `src/test/java/com/bookshelf/FrontendUiTest.java` (static-scan assertions for the new ids)

**Interfaces:**
- Consumes: REST routes from Task 3.
- Produces (ids): button `#suggestions-toggle` (text "To buy", after `#series-toggle`), panel `#suggestions-panel` with `#suggestions-filter` (placeholder "Filter series..."), radios `name="suggestions-status"` values `all|out|upcoming` (labels "All", "Out now", "Upcoming"), list `#suggestions-list`; dialog `#series-book-dialog` with form `#series-book-form` (Number, Title, Release date, Note, Store link, Cover URL; buttons Save, Delete, Cancel).

- [ ] **Step 1: Add `FrontendUiTest` assertions** that `index.html` contains the ids above and `app.js` registers listeners for `suggestions-toggle` and `series-book-form`. Run `./gradlew test --tests "*FrontendUiTest"` → FAIL.
- [ ] **Step 2: Implement.** Behaviour, as the spec's sketch:
  - Opening "To buy" closes Series and Stats; opening Series or Stats closes "To buy".
  - One section per `SuggestionGroup`: header with cover of `coverBookId` (`/books/{id}/cover`, placeholder on error), series name large (button; click closes the panel and calls `setSeriesFilter(name)`), author, `statusText`, "N to buy", and an "Add book" button. Below, cards: cover (`/series-books/{id}/cover` only when `hasCover`, otherwise the book placeholder), "Book N", title, "Out <date>" or an "Upcoming" badge with date or note, store link when `url` is set, and an edit button opening the dialog.
  - Filter field matches series name; radios call `GET /suggestions?status=`.
  - Dialog Save → `PUT /series/books?name=` with only the changed fields plus `number`; Delete → `DELETE /series-books/{id}`; both reload the panel. Errors shown with the existing toast.
  - Series panel: a "To buy" column with the count per series, from one `GET /suggestions` call made alongside `/series`.
- [ ] **Step 3: Run** `./gradlew test` → PASS (CSP and auth scans included).
- [ ] **Step 4: Manual check.** Rebuild dev Docker (`docker compose -f docker-compose.yml -f docker-compose.dev.yml up --build -d`), add a known book through the dialog on a real series, see it in "To buy" with header and card, filter Out now/Upcoming, click the series name, delete it again. No console errors.
- [ ] **Step 5: Commit** `feat: To buy panel`
