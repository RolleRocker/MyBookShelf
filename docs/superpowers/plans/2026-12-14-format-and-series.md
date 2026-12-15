# Format and Series Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Books get a format (audiobook / e-book / print) and a series with a number; the app shows a series overview with computed status plus hand-entered "latest released" / "upcoming".

**Architecture:** Hexagonal, as the rest of the app. `format`, `series`, `seriesNumber` are plain fields on `Book`, validated in `BookService`. A new `series` table holds only hand-entered fields, keyed by `LOWER(TRIM(name))`; `SeriesService` (domain) computes the overview by grouping books. New `SeriesController` (REST) and two MCP tools sit on `SeriesService`.

**Tech Stack:** Java 17, hand-built HTTP server, PostgreSQL via JDBC, Gson, JUnit 5, vanilla JS frontend. Python 3 for the one-time migration script.

**Spec:** `docs/superpowers/specs/2026-12-14-format-and-series-design.md`

## Global Constraints

- `domain` imports nothing from `adapter`/`framework`; `adapter/in` never uses `adapter/out` (`ArchitectureTest`).
- Book rules live in `BookService`; controllers only parse input.
- PUT is a partial update: missing field unchanged, explicit `null` clears.
- All errors are JSON `{"error":"message"}`; validation → 400, unknown series → 404.
- Migrations use `ADD COLUMN IF NOT EXISTS` / `CREATE TABLE IF NOT EXISTS` in `DatabaseConfig.runMigrations`.
- New GET routes stay protected (do not touch `App.createAuthMiddleware`).
- Frontend: no inline scripts or `on*=` handlers, `el.hidden` for show/hide, filter/sort/group handlers call `refreshCurrentView()`, render text via `escapeHtml`/`h()`.
- New UI strings in English. User-entered series text is shown as written.
- Limits: `series` 200 chars, `seriesNumber` 0–9999, `latestReleased`/`upcoming` 500, series `notes` 2000, series `name` 200 and not blank.
- Format values exactly `AUDIOBOOK`, `EBOOK`, `PRINT`; error message exactly `format must be one of AUDIOBOOK, EBOOK, PRINT`.
- Series identity: `LOWER(TRIM(name))`. Blank series → null.

## Review Focus

1. Series names with `/`, `&`, `%`, `'`, `[ ]` (real Audible data) must round-trip through `GET/PUT /series?name=` and the frontend link. → `SeriesApiTest.seriesNameWithSlashAndAmpersandRoundTrips` (Task 6).
2. Same series typed with different case/whitespace ("Cradle" vs " cradle ") must be one series, not two. → `SeriesServiceTest.groupsCaseAndWhitespaceInsensitively` (Task 4).
3. Old CSV files without the new columns must still import. → `BookApiTest.testImportOldCsvWithoutFormatColumns` (Task 3).
4. A PUT that omits `format`/`series` must not clear them (partial update), while explicit `null` does. → `BookApiTest.testUpdateKeepsSeriesWhenOmittedAndClearsOnNull` (Task 2).
5. Renaming a series onto an existing series name must merge, not fail or lose the stored fields of the target. → `SeriesServiceTest.renameOntoExistingSeriesKeepsTargetFields` (Task 4).

---

### Task 1: Book format and series fields (domain + persistence)

**Files:**
- Create: `src/main/java/com/bookshelf/domain/model/BookFormat.java`
- Modify: `src/main/java/com/bookshelf/domain/model/Book.java` (fields + getters/setters + builder)
- Modify: `src/main/java/com/bookshelf/domain/service/BookService.java` (`validate`)
- Modify: `src/main/java/com/bookshelf/adapter/out/persistence/DatabaseConfig.java` (migration)
- Modify: `src/main/java/com/bookshelf/adapter/out/persistence/JdbcBookRepository.java` (`save`, `update`)
- Modify: `src/main/java/com/bookshelf/adapter/out/persistence/BookRowMapper.java`
- Test: `src/test/java/com/bookshelf/domain/service/BookServiceTest.java`

**Interfaces:**
- Produces: `enum BookFormat { AUDIOBOOK, EBOOK, PRINT }`; `Book.getFormat()/setFormat(BookFormat)`, `Book.getSeries()/setSeries(String)`, `Book.getSeriesNumber()/setSeriesNumber(Double)`; `BookService.MAX_SERIES_LENGTH = 200`, `BookService.MAX_SERIES_NUMBER = 9999`.

- [ ] **Step 1: Write failing tests in `BookServiceTest`**
  - `seriesIsTrimmedAndBlankBecomesNull`: create with series `"  Cradle "` → stored `"Cradle"`; with `"   "` → `null`.
  - `seriesLongerThan200IsRejected`: 201 chars → `BookValidationException` with message `"series must be at most 200 characters"` (match the existing `checkLength` wording; read it first).
  - `seriesNumberOutOfRangeIsRejected`: `-1` and `10000` → `BookValidationException` `"seriesNumber must be between 0 and 9999"`; `0.25` and `9999` accepted.
  - `formatIsStored`: create with `BookFormat.AUDIOBOOK` → `repository.findById(...).getFormat() == AUDIOBOOK`.
- [ ] **Step 2: Run** `./gradlew test --tests "com.bookshelf.domain.service.BookServiceTest"` → compile FAIL (no `BookFormat`).
- [ ] **Step 3: Implement.** Add enum and fields. In `BookService.validate`, normalise series (trim, blank→null) before `checkLength(series, "series", MAX_SERIES_LENGTH)`, then the number range check. Migration in `DatabaseConfig.runMigrations`, after the `finished_at` block:
  ```sql
  ALTER TABLE books ADD COLUMN IF NOT EXISTS format VARCHAR(20) DEFAULT NULL;
  ALTER TABLE books ADD COLUMN IF NOT EXISTS series VARCHAR(200) DEFAULT NULL;
  ALTER TABLE books ADD COLUMN IF NOT EXISTS series_number NUMERIC(6,2) DEFAULT NULL;
  CREATE INDEX IF NOT EXISTS idx_books_series_lower ON books(LOWER(series));
  ```
  `save`/`update`: append the three columns (`format` as `name()` or null; `series_number` via `setObject(..., BigDecimal)` or `setNull(Types.NUMERIC)`). `BookRowMapper`: read them (`getBigDecimal` → `doubleValue()`, null-safe; `format` via `BookFormat.valueOf`, null-safe).
- [ ] **Step 4: Run** the same test → PASS; then `./gradlew test` → all green.
- [ ] **Step 5: Verify JDBC by hand** (no JDBC tests exist): `docker compose -f docker-compose.yml -f docker-compose.dev.yml up --build -d`, then
  `curl -s -X POST localhost:8080/books -H "Content-Type: application/json" -d '{"title":"T","author":"A","readStatus":"WANT_TO_READ"}'` → 201 (columns exist; old rows still load: `curl -s "localhost:8080/books?page=1&size=1"` → 200). Delete the test book.
  *Format/series are not parsed from JSON until Task 2; this step only proves the migration and mapper.*
- [ ] **Step 6: Commit** `feat: format and series fields on Book`

### Task 2: REST — parse, filter, sort

**Files:**
- Modify: `src/main/java/com/bookshelf/adapter/in/http/BookController.java` (`handleCreateBook`, `handleUpdateBook`, `handleGetBooks`)
- Test: `src/test/java/com/bookshelf/BookApiTest.java`

**Interfaces:**
- Consumes: Task 1 fields.
- Produces: JSON fields `format`, `series`, `seriesNumber` on every book; query params `format=`, `series=`, `sort=series`.

- [ ] **Step 1: Write failing tests in `BookApiTest`**
  - `testCreateWithFormatAndSeries`: POST `{"format":"AUDIOBOOK","series":"Cradle","seriesNumber":10,...}` → 201, body has the three values.
  - `testUnknownFormatIs400`: `"format":"VINYL"` → 400, `error == "format must be one of AUDIOBOOK, EBOOK, PRINT"`.
  - `testUpdateKeepsSeriesWhenOmittedAndClearsOnNull` (Review Focus 4): PUT `{"title":"X"}` keeps series/format; PUT `{"series":null,"format":null}` clears both.
  - `testFilterByFormat`: two books, one AUDIOBOOK → `?format=AUDIOBOOK` returns one; `?format=audiobook` also returns it (case-insensitive); `?format=VINYL` → 400 same message.
  - `testFilterBySeriesCombinesWithSearchAndPaging`: `?series=cradle&search=Reaper&page=1` returns only the matching book in the paged shape.
  - `testSortBySeries`: books (Cradle #2, Cradle #1, Arcane #1, no series) with `?sort=series,asc` → order Arcane #1, Cradle #1, Cradle #2, no-series last.
- [ ] **Step 2: Run** `./gradlew test --tests "com.bookshelf.BookApiTest"` → the new tests FAIL.
- [ ] **Step 3: Implement.** A `parseFormat(JsonObject)` helper throwing `IllegalArgumentException` with the exact message; `seriesNumber` via a `safeGetDouble`. Create and update follow the existing pattern (parse first, then `if (json.has(...))`). In `handleGetBooks`, apply `format`/`series` as post-filters right after the existing `readStatus` post-filter (series match: `equalsIgnoreCase` on trimmed). Add `case "series"` to the sort switch: comparator by lower-case series with nulls last (also when `desc`: nulls stay last), then number (nulls last), then title.
- [ ] **Step 4: Run** `./gradlew test` → all green.
- [ ] **Step 5: Commit** `feat: format and series in the books API`

### Task 3: CSV export and import

**Files:**
- Modify: `src/main/java/com/bookshelf/adapter/in/http/BookCsvController.java` (`CSV_COLUMNS`, export loop, `parseMyBookShelfRow`)
- Test: `src/test/java/com/bookshelf/BookApiTest.java`

- [ ] **Step 1: Write failing tests**
  - `testExportHasFormatAndSeriesColumns`: header ends with `,format,series,seriesNumber`; a book row ends with `,AUDIOBOOK,Cradle,10`.
  - `testImportFormatAndSeriesRoundTrip`: export → import → the new book has the same three values. `seriesNumber` `0.5` survives.
  - `testImportOldCsvWithoutFormatColumns` (Review Focus 3): the existing 17-column header imports with format/series null.
  - `testImportUnknownFormatCountsAsRowError`: `format=VINYL` → that row in `errors`, others imported.
- [ ] **Step 2: Run** → FAIL.
- [ ] **Step 3: Implement.** Export writes whole numbers without `.0`. Import reads by column name (already how `getCsvCol` works).
- [ ] **Step 4: Run** `./gradlew test` → green.
- [ ] **Step 5: Commit** `feat: format and series in CSV export/import`

### Task 4: Series domain — overview, update, rename

**Files:**
- Create: `src/main/java/com/bookshelf/domain/model/Series.java` (stored fields)
- Create: `src/main/java/com/bookshelf/domain/model/SeriesOverview.java` (computed)
- Create: `src/main/java/com/bookshelf/domain/port/out/SeriesRepository.java`
- Create: `src/main/java/com/bookshelf/adapter/out/persistence/InMemorySeriesRepository.java`
- Create: `src/main/java/com/bookshelf/domain/exception/SeriesNotFoundException.java`
- Create: `src/main/java/com/bookshelf/domain/service/SeriesService.java`
- Test: `src/test/java/com/bookshelf/domain/service/SeriesServiceTest.java`

**Interfaces:**
- Produces:
  - `Series`: `String name, latestReleased, upcoming, notes; LocalDate checkedAt; Instant updatedAt`; `static String key(String name)` = `name.trim().toLowerCase(Locale.ROOT)`.
  - `SeriesRepository`: `List<Series> findAll()`, `Optional<Series> findByName(String name)` (by key), `Series upsert(Series s)`, `boolean delete(String name)`.
  - `SeriesOverview` (Gson-serialised as is): `String name; List<BookRef> books; List<Double> finished, reading, notStarted, dnf; List<Integer> missing; int unnumbered; String statusText; boolean active; String latestReleased, upcoming, notes; String checkedAt` (ISO date or null). `record BookRef(UUID id, String title, Double seriesNumber, String readStatus, String format)`.
  - `SeriesService(BookRepository books, SeriesRepository series)`:
    - `List<SeriesOverview> overview(boolean activeOnly)` sorted by name case-insensitively.
    - `Optional<SeriesOverview> find(String name)`.
    - `SeriesOverview update(String name, Map<String, Object> fields)`: keys `latestReleased`, `upcoming`, `notes`, `checkedAt` (String `YYYY-MM-DD` or null), `name` (rename). Partial: absent key unchanged, null clears. Throws `SeriesNotFoundException` if no book has the series, `BookValidationException` on bad input (limits from Global Constraints; bad date → `"checkedAt must be a date (YYYY-MM-DD)"`).
- Consumes: `BookRepository.findAll()`, `BookRepository.update(UUID, Book)`.

- [ ] **Step 1: Write failing tests in `SeriesServiceTest`** (in-memory repositories, books built directly):
  - `groupsCaseAndWhitespaceInsensitively` (Review Focus 2): "Cradle" and " cradle " → one overview entry, display name from the most common spelling (tie: the first book's).
  - `booksSortedByNumberThenTitle`: numbers 2, null, 1 → order 1, 2, null.
  - `statusTextCollapsesRanges`: finished 1–8 and 10, reading 11 → `statusText == "Books 1–8, 10 finished · 9 missing · 11 reading"`, `missing == [9]`.
  - `fractionalNumbersNeverCountAsMissing`: finished 0.5, 1, 3 → `missing == [2]`, status `"Books 0.5, 1, 3 finished · 2 missing"`.
  - `singleBookUsesSingular`: only #1 finished → `"Book 1 finished"`.
  - `unnumberedBooksAreCounted`: two books without number → `unnumbered == 2`, status ends with `"2 unnumbered"`.
  - `activeWhenAnythingLeftOrUpcoming`: all finished → `active == false`; one WANT_TO_READ → true; all finished but `upcoming` set → true; all finished with a gap → true.
  - `overviewActiveOnlyFiltersInactive`.
  - `storedFieldsJoinByKey`: upsert `Series("CRADLE", latestReleased "Bok 12")` → overview for "Cradle" shows it.
  - `updateIsPartialAndValidates`: set `upcoming`; later update with only `notes` keeps `upcoming`; `latestReleased` 501 chars → exception; `checkedAt "2026-13-01"` → exception.
  - `updateUnknownSeriesThrowsNotFound`.
  - `renameUpdatesEveryBookAndMovesStoredRow`: rename "Cradle" → "Cradle Saga": all books changed, stored row now under the new key, old key gone.
  - `renameOntoExistingSeriesKeepsTargetFields` (Review Focus 5): both have stored rows → after rename, books merged; target's non-null fields win, source fills only the target's nulls.
- [ ] **Step 2: Run** `./gradlew test --tests "com.bookshelf.domain.service.SeriesServiceTest"` → compile FAIL.
- [ ] **Step 3: Implement.** Status text algorithm (the tests fix it; this is the rule):
  ```
  groups in order: finished(FINISHED), reading(READING), not started(WANT_TO_READ), DNF(DNF), missing
  each non-empty group → "<ranges> <label>"; whole numbers in a run of +1 collapse to "a–b" (en dash);
  fractional numbers are listed alone; numbers print without ".0".
  the first part is prefixed "Book " if it holds exactly one number, else "Books ".
  if unnumbered > 0 → append "<n> unnumbered". parts joined with " · ".
  missing = whole numbers in 1..max(whole owned numbers) that no book has.
  ```
  Rename sets `series` on each matching book and calls `BookRepository.update` with a fresh `updatedAt` (no `BookService` needed: only the series field changes, validated here against `MAX_SERIES_LENGTH`).
- [ ] **Step 4: Run** → PASS; `./gradlew test` → green (incl. `ArchitectureTest`).
- [ ] **Step 5: Commit** `feat: series overview domain service`

### Task 5: JDBC series repository

**Files:**
- Create: `src/main/java/com/bookshelf/adapter/out/persistence/JdbcSeriesRepository.java`
- Modify: `src/main/java/com/bookshelf/adapter/out/persistence/DatabaseConfig.java`

**Interfaces:**
- Consumes: `SeriesRepository` from Task 4.

- [ ] **Step 1: Migration** in `runMigrations` (after the shelves block): the `CREATE TABLE IF NOT EXISTS series (...)` from the spec, exactly.
- [ ] **Step 2: Implement** `JdbcSeriesRepository` like `JdbcShelfRepository`: `upsert` = `INSERT ... ON CONFLICT (name_key) DO UPDATE SET name=..., latest_released=..., upcoming=..., checked_at=..., notes=..., updated_at=NOW()`.
- [ ] **Step 3: Verify by hand** after Task 6 is wired (Task 6 Step 5 covers it). Here: `./gradlew compileJava` → BUILD SUCCESSFUL.
- [ ] **Step 4: Commit** `feat: JDBC series repository`

### Task 6: Series REST API

**Files:**
- Create: `src/main/java/com/bookshelf/adapter/in/http/SeriesController.java`
- Modify: `src/main/java/com/bookshelf/App.java` (wire `JdbcSeriesRepository`, `SeriesService`, `SeriesController`; new `public static void addSeriesRoutes(Router router, SeriesController c)`, called in `main` after `createRouter`)
- Test: `src/test/java/com/bookshelf/SeriesApiTest.java` (setup copied from `BookApiTest`, plus `App.addSeriesRoutes`)

**Interfaces:**
- Consumes: `SeriesService` (Task 4).
- Produces: `GET /series[?status=active]` → JSON array of `SeriesOverview`; `GET /series?name=X` → one object; `PUT /series?name=X` with JSON body (keys as `SeriesService.update`).
  `createRouter`'s signature is NOT changed (9 test classes call it).

- [ ] **Step 1: Write failing tests in `SeriesApiTest`**
  - `listReturnsOverview`; `activeFilter`; `getOneByName`; `getUnknownIs404` (`{"error":"Series not found"}`).
  - `putUpdatesFieldsAndRenames`; `putValidationIs400`; `putUnknownIs404`.
  - `seriesNameWithSlashAndAmpersandRoundTrips` (Review Focus 1): series `"Ascend Online [publication order] & 1/2 %"` → `GET /series?name=<URLEncoder.encode(...)>` → 200 with that exact name; PUT the same way works.
  - `requiresAuth`: no token → 401.
- [ ] **Step 2: Run** `./gradlew test --tests "com.bookshelf.SeriesApiTest"` → FAIL.
- [ ] **Step 3: Implement.** One handler for `GET /series` switching on `name`; `PUT /series` requires `name` (400 `"name is required"` otherwise). Map `SeriesNotFoundException` → 404, `BookValidationException`/`IllegalArgumentException` → 400. Serialise with `GsonFactory`.
- [ ] **Step 4: Run** `./gradlew test` → green.
- [ ] **Step 5: Manual check (covers Task 5):** rebuild dev Docker; `curl -s "localhost:8080/series?status=active" | head -c 400` → JSON array; `curl -s -X PUT "localhost:8080/series?name=Cradle" -H "Content-Type: application/json" -H "Origin: http://localhost:8080" -d '{"notes":"x"}'` → 200; restart container; GET again → notes still `"x"`; PUT `{"notes":null}`.
- [ ] **Step 6: Commit** `feat: series REST API`

### Task 7: MCP tools

**Files:**
- Modify: `src/main/java/com/bookshelf/adapter/in/mcp/McpToolHandler.java`, `McpController.java`
- Modify: `src/main/java/com/bookshelf/App.java` (pass `SeriesService`)
- Modify: `.claude/rules/mcp.md` (tool list)
- Test: `src/test/java/com/bookshelf/McpTest.java`

**Interfaces:**
- `McpController(BookRepository, ShelfRepository, SeriesService)`; keep the old 2-arg constructor delegating with `null` (series tools then answer `"Series are not available."`).
- Tools: `list_books` gains `format`, `series` (same semantics as REST); `list_series` `{active_only?: boolean}` → one line per series `"<name>: <statusText> | latest: <latestReleased or —> | upcoming: <upcoming or —> (checked <date or never>)"`; `update_series` `{name (required), latest_released?, upcoming?, checked_at?, notes?}` → calls `SeriesService.update` (snake_case → camelCase keys), returns the updated line, or the error message text for not-found/validation (as tool text, not a JSON-RPC error, like the other tools).

- [ ] **Step 1: Write failing tests in `McpTest`**: tools/list contains `list_series` and `update_series`; `list_books` with `format`; `list_series` text for a seeded series; `update_series` sets `upcoming` and `checked_at`, and a second `list_series` shows it; `update_series` for an unknown series returns text containing `"not found"`.
- [ ] **Step 2: Run** → FAIL. **Step 3: Implement.** **Step 4: Run** `./gradlew test` → green.
- [ ] **Step 5: Commit** `feat: MCP list_series and update_series`

### Task 8: Frontend — card, form, filter, group by series

**Files:**
- Modify: `static/index.html` (edit form fields after `edit-genre`; format `<select id="format-filter">` before `sort-select`; `<option value="series,asc">Series</option>` in `sort-select`; `Group by Series` button `id="group-series-toggle"` next to `group-toggle`; a `<datalist id="series-names">`)
- Modify: `static/app.js` (`createBookCard`, edit-form load/save around lines 729–776, `renderBooks`, query building for `format`, toggles near line 2150)
- Modify: `static/style.css`

- [ ] **Step 1: Implement.**
  - Card: format badge `badge badge-format` with `🎧 Audiobook` / `📱 E-book` / `📖 Print` next to genre; under the author `<a class="book-series" data-series="…">Cradle #10</a>` (number omitted when null). A click calls the series-filter path below.
  - Edit form: `<select id="edit-format">` (Not set / Audiobook / E-book / Print), `<input id="edit-series" list="series-names">`, `<input id="edit-series-number" type="number" step="0.01" min="0" max="9999">`. Save sends `format`, `series`, `seriesNumber` (empty → null).
  - Datalist filled from `GET /series` names when the form opens (cache per page load).
  - Format filter adds `format=` to the books query; series filter (from a card or the overview) adds `series=` and `sort=series,asc` and shows the existing filter-chip pattern used by `updateSubjectFilterChip` with a clear button.
  - Group by Series: `groupBySeries` flag, mutually exclusive with `groupByAuthor`; groups sorted by name, books by number, "No series" last. Reuse `renderBooksGrouped` by parameterising the key function rather than copying it.
  - All handlers call `refreshCurrentView()`.
- [ ] **Step 2: Run** `./gradlew test --tests "com.bookshelf.FrontendUiTest" --tests "com.bookshelf.ContentSecurityPolicyTest" --tests "com.bookshelf.FrontendAuthTest"` → PASS.
- [ ] **Step 3: Manual check** in Chrome against dev Docker: badge and series line on a Cradle book; edit a book's series number and save; format filter Audiobook; Group by Series. Screenshot.
- [ ] **Step 4: Commit** `feat: format and series in the web UI`

### Task 9: Frontend — series overview panel

**Files:**
- Modify: `static/index.html` (`Series` button `id="series-toggle"` next to `stats-toggle`; `<div id="series-panel" class="series-panel" hidden>` next to `stats-panel`; edit dialog `id="series-edit-dialog"`)
- Modify: `static/app.js`, `static/style.css`

- [ ] **Step 1: Implement** the table from the spec (columns Series / In your library / Latest released / Upcoming), "Active only" checkbox (default on → `GET /series?status=active`), a text filter on name (client-side), "checked YYYY-MM-DD" under latest/upcoming when set. Series name click → closes the panel and applies the series filter from Task 8. Pencil → dialog with latest released, upcoming, checked date (prefilled with today when empty), notes, name; Save → `PUT /series?name=` with `encodeURIComponent`; reload panel. Stats and Series panels are mutually exclusive.
- [ ] **Step 2: Run** the three frontend static tests → PASS; `./gradlew test` → green.
- [ ] **Step 3: Manual check** in Chrome: panel lists active series; edit Cradle's upcoming; reload; value persists; click a name → grid filtered in number order. Screenshot.
- [ ] **Step 4: Commit** `feat: series overview panel`

### Task 10: Docs

**Files:** `CLAUDE.md` (Data Model notes: format/series fields; `GET /books` filter list gains `format`/`series` post-filters and `sort=series`; MCP line), `.claude/rules/http.md` (SSRF allowlist: add `m.media-amazon.com`, missed in PR #6), `README.md` if it lists endpoints.

- [ ] **Step 1: Edit**, keeping each file's style. **Step 2: Commit** `docs: format, series, MCP tools`

### Task 11: One-time data migration

**Files:**
- Create: `scripts/migrate_format_series.py`

**Interfaces:**
- Consumes: `GET /books`, `PUT /books/{id}`, `GET /series`, `PUT /series?name=` (dev mode, no auth, `Origin: http://localhost:8080` header on PUT).

- [ ] **Step 1: Write the script** (stdlib only; `--dry-run` default, `--apply` to write; `--markdown <path>`):
  1. For each book with subject `Ljudbok` → `format: AUDIOBOOK`.
  2. Subject matching `^Serie: (.+?)\s*,\s*Book ([\d.]+)` → `series`, `seriesNumber`; `^Serie: (.+)$` without a number → only `series`. For a tag holding two series (`X, Book 1, Y, Book 1`) take the first. For `Book 1-3` take 1.
  3. New subjects = old minus `Ljudbok` and `Serie: …`; send `subjects` (null if empty).
  4. Only PUT books where something changes (idempotent). One PUT per book: `{format, series, seriesNumber, subjects}`.
  5. Parse the `## Serieöversikt` table in the markdown: columns 1 (series, strip ` 🆕`), 3 (`latestReleased`), 4 (`upcoming`); strip `✔ ` and `**`; `?`, `—`, `-` → skip that field; `checkedAt 2026-09-30`. PUT `/series?name=` only for names that `GET /series?name=` finds; collect the rest.
  6. Print counts per step and the unmatched series names.
- [ ] **Step 2: Backup:** `docker exec mybookshelf-db-1 pg_dump -U bookshelf bookshelf > /c/Users/rolan/MyBookShelf-backups/bookshelf-$(date +%Y%m%d-%H%M%S).sql` → non-empty file.
- [ ] **Step 3: Dry run:** `python -I scripts/migrate_format_series.py --markdown "C:/Users/rolan/OneDrive/Skrivbord/audible_komplett_v3.md"` → expected about 923 format updates, ~786 series, ~20 series seeded. Review the unmatched list.
- [ ] **Step 4: Apply** with `--apply`; run the dry run again → `0` changes (idempotent).
- [ ] **Step 5: Verify:** `docker exec mybookshelf-db-1 psql -U bookshelf -d bookshelf -tAc "select count(*) filter (where format='AUDIOBOOK'), count(series), count(*) filter (where subjects::text like '%Ljudbok%' or subjects::text like '%Serie: %') from books"` → `923|~786|0`; series panel shows Cradle with `Books 1–8, 10 finished · 9 missing …` and its seeded latest/upcoming.
- [ ] **Step 6: Commit** `chore: one-time format/series migration script`
