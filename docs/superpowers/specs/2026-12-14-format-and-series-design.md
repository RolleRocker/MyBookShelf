# Format and series

*2026-12-14. Status: approved by the user (tags `Ljudbok` and `Serie: …` are removed in the migration).*

## Why

The user's library now holds 923 Audible audiobooks next to 15 paper books. Two things
are missing in the app:

1. **Format**: the app cannot tell an audiobook from a paper book. Today it shows only
   through the subject tag `Ljudbok`, which the import added.
2. **Series**: the user follows many series (Cradle, He Who Fights with Monsters, ...)
   and has kept a series overview by hand in `audible_komplett_v3.md`: per series, which
   books are finished, which are missing from the library, the latest book released and
   the next one coming. The app should show this overview, so the markdown file is no
   longer needed.

## Goals

- Every book has an optional **format**: audiobook, e-book or paper (or not set).
- Every book has an optional **series** and **number in series**.
- A **series overview** in the app, matching the markdown table:
  `Serie | Status i ditt bibliotek | Senaste ute | Kommande`.
  - "Status i ditt bibliotek" is **computed** from the books: finished, in progress,
    not started, and gaps ("bok 9 saknas").
  - "Senaste ute" and "Kommande" are **entered by hand** per series, with the date they
    were last checked. The user edits them in the app; Claude can update them through
    MCP when asked ("kolla nya delar i mina serier").
- The existing data is migrated: the 923 audiobooks get format and series from what the
  import already stored.

## Non-goals

- No automatic lookup of new releases (Audible has no open API; scraping breaks). The
  user chose manual entry plus Claude via MCP.
- No narrator or listening-time fields. Narrators stay as the `Uppläsare: ...` tag.
- No format or series in the statistics panel or reading goals (can come later).
- No series as a standalone object that books link to (approach 2 below, rejected).

## Anti-goals

- Never lose or overwrite the user's books. The migration takes a pg_dump first and is
  safe to run twice.
- "Senaste ute"/"Kommande" must never look fresher than they are: always shown with
  their checked date, and blank rather than guessed.

## Approaches

1. **Series name and number on the book, plus a small `series` table for the
   hand-entered fields** (chosen). A series is identified by its name. The overview is
   computed by grouping books on the series name; a `series` row only exists once the
   user (or Claude) enters something for that series.
2. **Series as its own entity that books link to.** Robust to renames, but roughly twice
   the work (CRUD API for series, picking a series from a list in the form) for little
   gain in a personal app. Rejected by the user.
3. **Reuse shelves.** ~497 series would flood the real shelves, and shelves have neither
   a number per book nor release fields. Rejected.

## Design

### Data model

`Book` gets three nullable fields:

| Field | Java | DB column | Notes |
|---|---|---|---|
| `format` | `BookFormat` enum: `AUDIOBOOK`, `EBOOK`, `PRINT` | `format VARCHAR(20)` | null = not set |
| `series` | `String`, max 200 | `series VARCHAR(200)` | trimmed; blank → null |
| `seriesNumber` | `Double` | `series_number NUMERIC(6,2)` | 0–9999, e.g. `10`, `1.5`, `0.25`; null allowed even with a series |

New table `series`, for the hand-entered fields only:

```sql
CREATE TABLE IF NOT EXISTS series (
    name_key      VARCHAR(200) PRIMARY KEY,   -- LOWER(TRIM(name)), the join key
    name          VARCHAR(200) NOT NULL,      -- display name as last written
    latest_released VARCHAR(500),             -- free text, e.g. "Bok 12 (maj 2025)"
    upcoming        VARCHAR(500),             -- free text, e.g. "Bok 13 — 6 okt 2026"
    checked_at      DATE,                     -- when latest/upcoming were last checked
    notes           TEXT,                     -- max 2000
    updated_at      TIMESTAMP NOT NULL DEFAULT NOW()
);
CREATE INDEX IF NOT EXISTS idx_books_series_lower ON books(LOWER(series));
```

Free text, not structured numbers and dates, because the source data is messy ("Bok 8 —
ej bekräftad som ljudbok", "inget datum hittat") and the user reads it, the app does not
compute with it.

Books and series match case-insensitively on the trimmed name. A series row with no
books left still exists, but the overview only lists series that have books.

Migrations follow the existing pattern in `DatabaseConfig`
(`ADD COLUMN IF NOT EXISTS`, `CREATE TABLE IF NOT EXISTS`), so they are safe to re-run.

### Domain (hexagonal)

- `domain/model`: `BookFormat`, `Series` (the stored fields), `SeriesOverview` (computed,
  one per series: name, books in number order, finished/in progress/not started numbers,
  missing numbers, plus the stored `Series` fields).
- `domain/port/out/SeriesRepository`: `findAll()`, `findByName(name)`, `upsert(Series)`,
  `delete(name)`. `InMemorySeriesRepository` for tests and `JdbcSeriesRepository` for
  production.
- `domain/service/SeriesService`:
  - `overview()` groups all books with a series by `LOWER(TRIM(series))`, sorts the books
    by number (nulls last, then title), joins the stored fields, and computes the status.
  - `update(name, fields)` validates and upserts the stored fields (partial update, like
    `PUT /books`).
  - `rename(oldName, newName)` renames the series on every book and moves its stored
    row, in one step.
- `BookService.validate` gets the new length and range rules. Format and series go
  through `BookService`, like every other book field.

**Computed status** (only whole-numbered books count for gaps):

- Missing = whole numbers from 1 to the highest owned whole number that no book has.
  Books with fractional numbers (0.5, novellas) are listed but never count as gaps.
  Omnibus titles "Book 1-3" are stored with their first number (1); the gap logic counts
  only that number, which can produce false "missing" for 2 and 3. Acceptable; the user
  can set the number by hand.
- Status text in the UI's language (English), with the same content as the markdown
  file: `Books 1–8, 10 finished · 9 missing · 11 reading`.
  Ranges are collapsed (1,2,3 → 1–3). Groups: finished (FINISHED), reading (READING),
  not started (WANT_TO_READ), DNF (DNF), missing (gaps).

### REST API

- `GET /books?format=AUDIOBOOK` and `GET /books?series=Cradle` filter (exact match,
  case-insensitive). They post-filter like `readStatus`, so they combine with search,
  genre and paging.
- `GET /books?sort=series`: by series name, then number, then title. Books without a
  series last.
- `POST /books`, `PUT /books/{id}`: accept `format`, `series`, `seriesNumber`. Unknown
  format → 400 `{"error":"format must be one of AUDIOBOOK, EBOOK, PRINT"}`. PUT stays a
  partial update; explicit null clears.
- `GET /series`: the overview, one entry per series, sorted by name. Optional
  `?status=active` keeps only series with something left to read (not every owned book is
  finished, or `upcoming` is set).
- `GET /series?name=<name>`: one series. 404 if no book has it. (The name is a query
  parameter, not a path segment: series names contain `/`, `&` and `%`, and the router
  does not decode path segments.)
- `PUT /series?name=<name>`: update `latestReleased`, `upcoming`, `checkedAt` (YYYY-MM-DD),
  `notes`, and optionally `name` (rename). 404 if no book has the series.
- All new GET routes are protected by default (`App.createAuthMiddleware` is not
  changed). Errors are JSON `{"error": "..."}` as everywhere else.

### CSV import and export

- Export gets three new columns at the end: `format`, `series`, `seriesNumber`.
- The MyBookShelf import reads them when present; old CSV files without them still
  import (columns are looked up by name).
- Goodreads import: unchanged.

### MCP

- `list_books` gets optional `format` and `series` filters.
- New `list_series`: the overview (same data as `GET /series`), with an optional
  `active_only` flag.
- New `update_series`: sets `latest_released`, `upcoming`, `checked_at`, `notes` for one
  series. This is the first MCP tool that writes; it writes only these four free-text
  fields, never books. Same auth as the rest of `/mcp`.
- `.claude/rules/mcp.md` gets the new tool list.

### Web page

1. **Book card**: a small format badge next to the genre badge (🎧 Audiobook, 📱 E-book,
   📖 Print), and under the author a series line, e.g. `Cradle #10`, which is a
   link that opens that series' view.
2. **Edit form**: a format select (Not set / Audiobook / E-book / Print) and two
   fields: series (text input with suggestions from existing series names) and number.
3. **Filter**: a format filter next to the existing sort control (All formats /
   Audiobook / E-book / Print).
4. **Group by series**: next to the existing "Group by Author" toggle. Groups are sorted
   by series name, books by number; books without a series end up in a "No series"
   group at the end. Group by Author and Group by Series are mutually exclusive.
5. **Series overview**: a new "Series" button next to the stats toggle opens a panel
   with the table:

   ```
   Series                                       [ Active only ☑ ]   [search series…]
   ┌──────────────────────┬─────────────────────────────┬─────────────────────┬──────────────────────┐
   │ Series               │ In your library             │ Latest released     │ Upcoming             │
   ├──────────────────────┼─────────────────────────────┼─────────────────────┼──────────────────────┤
   │ He Who Fights with … │ Books 1–9 finished          │ Bok 12 (maj 2025)   │ Bok 13 — 6 okt 2026  │
   │ Cradle               │ 1–8, 10 finished · 9 missing│ Bok 12 + Threshold  │ Avslutad             │
   │                      │                             │ checked 2026-09-30  │                      │
   └──────────────────────┴─────────────────────────────┴─────────────────────┴──────────────────────┘
   ```

   - Clicking a series name filters the book grid to that series (in number order).
   - A pencil per row opens a small form for latest released, upcoming, checked date
     (defaults to today when saved) and notes, plus rename.
   - "Active only" is on by default, so the ~497 series do not all show at once.
   - "Latest released" and "Upcoming" show the user's free text as written (the seeded
     values are in Swedish, from the markdown file).
6. All new UI strings are in English, like the rest of the page (builder's call; the
   user can ask for Swedish). All rendering uses the existing `escapeHtml` / `h()` helpers, and no
   inline styles or scripts (the CSP and the static-scan tests `FrontendUiTest`,
   `ContentSecurityPolicyTest` must stay green).

### Data migration (one-time, after deploy)

A script in `scripts/` (not run at app start), run once by Claude against the running
app in dev mode, after a pg_dump to `C:\Users\rolan\MyBookShelf-backups\`:

1. Books with subject `Ljudbok` → `format = AUDIOBOOK`. The 15 other books: format left
   unset (the user sets them; some may be e-books).
2. Books with a subject `Serie: <name>, Book <n>` → `series = <name>`,
   `seriesNumber = <n>`. For "Book 1-3", the first number. For two series in one tag,
   the first. Without a number, only `series`.
3. Remove the `Ljudbok` and `Serie: ...` subjects (now duplicated in real fields). Keep
   `Uppläsare: ...`.
4. Seed the `series` table from the overview table in
   `C:\Users\rolan\OneDrive\Skrivbord\audible_komplett_v3.md` (~20 series): `Senaste
   ute` → `latestReleased`, `Kommande` → `upcoming`, `checkedAt = 2026-09-30`. Strip the
   ✔ and 🆕 marks; `?` and `—` become blank. Series names match books
   case-insensitively.
5. Print a summary: books updated per step, series seeded, series names in the file that
   matched no book.

The script goes through the REST API (`PUT /books/{id}`, `PUT /series/{name}`), so every
change passes `BookService` validation. Running it twice changes nothing the second time.

## Testing

- `BookServiceTest`: format/series validation, partial update and clearing.
- `SeriesServiceTest`: grouping, case-insensitive matching, sort order, gap detection
  (fractional numbers, null numbers), status text, rename, update.
- `BookApiTest`: the new filters and sort, unknown format → 400, CSV round-trip with the
  new columns, an old CSV without them.
- New `SeriesApiTest`: GET overview and one series, PUT, rename, 404s, auth required.
- `McpTest`: `list_series`, `update_series`, the new `list_books` filters.
- In-memory and JDBC repositories implement the same port. `ArchitectureTest` must stay
  green.
- Manual: the series overview with the real data in dev mode, compared with the
  markdown file.

## Left to the builder

- Exact CSS and placement of the new buttons, within the existing look.
- The suggestion list for series names (datalist or similar).
- How `SeriesOverview` is serialized beyond the fields named here.
- The script's language (Python, like the import converter, is fine).
