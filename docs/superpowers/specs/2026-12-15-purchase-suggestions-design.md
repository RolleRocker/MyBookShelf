# Purchase suggestions (köpförslag)

*2026-12-15. Status: approved by the user. All UI text in English, like the rest of the app.*

## Why

The user follows about 60 series and buys the next book when it comes out. Today the app only
knows "latest released" and "upcoming" as free text per series, so it cannot say *which*
books the user still has to buy to continue a series. The user wants a list (a tab) of
books to buy: clear about which series each book belongs to, with covers, and readable and
writable from MCP so Claude can fill it.

## Goals

- Per series, a list of **known books**: books that are out or announced, with number,
  title, release date, cover and a store link.
- A **To buy** panel that shows the known books the user does **not** own, grouped by
  series, with covers.
- A book disappears from the suggestions by itself as soon as the user owns it (a book in
  the library with the same series and number, any format, any status).
- MCP tools to list suggestions and to add, change and remove known books, so Claude can
  research and fill the lists ("fyll på köpförslagen för mina serier").

## Non-goals

- No automatic lookup of releases (no open Audible API; scraping breaks). Lists are filled by
  hand or by Claude through MCP, as with "latest released".
- No buying from the app; the store link only opens the store page.
- No "dismiss" state. A suggestion the user does not want is deleted.
- "Latest released" and "upcoming" text on the series stays as it is; it is not derived from
  the known books (could come later).

## Anti-goals

- Suggested books must never show up in the library, statistics, reading goals, CSV export or
  `GET /books`. They are not books the user owns.

## Approaches

- **A. Compute from numbers.** One "latest number" field per series; the panel shows
  "bok 11–13 att köpa". Low upkeep, but no titles or covers.
- **B. Known books per series (chosen).** A new table of known books per series, compared
  with the library. Titles, dates and covers. Costs the most to build, and the lists need
  refilling when new books come.
- **C. Placeholder books with a "not bought" status.** Reuses book cards, but the
  placeholders leak into the library, statistics and goals, and every filter has to exclude
  them (the anti-goal).

The user chose B: "kör på B med egna boklistor".

## Design

### Data

New table `series_book`:

| column | type | notes |
|---|---|---|
| `id` | UUID PK | |
| `series_key` | TEXT NOT NULL | `LOWER(TRIM(name))`, same key as the `series` table |
| `series_name` | TEXT NOT NULL | display name as last written |
| `number` | NUMERIC NOT NULL | 0–9999, decimals allowed (2.5), same rule as `Book.seriesNumber` |
| `title` | TEXT | max 500 |
| `release_date` | DATE | null = unknown |
| `release_note` | TEXT | max 200, free text: "ljudbok ej listad än", "2026, datum ej bekräftat" |
| `url` | TEXT | max 2048, `https://` only: store page |
| `cover_url` | TEXT | max 2048, `http(s)://` |
| `cover_data` | BYTEA | downloaded cover, as for books |
| `created_at`, `updated_at` | TIMESTAMPTZ | |

A unique index on `(series_key, number)`: one known book per number. Writing a number that
already exists updates that row (upsert), which keeps Claude's refills idempotent.

Migration with `CREATE TABLE IF NOT EXISTS`, as the other migrations.

Domain: `SeriesBook` model, a `SeriesBookRepository` port (`InMemory…` for tests, `Jdbc…`
for production), and the rules in a service (validation, upsert, suggestions). `domain`
stays free of adapter imports (`ArchitectureTest`).

### Suggestions

A known book is a **suggestion** when the library has no book whose normalized series equals
`series_key` and whose `seriesNumber` equals `number`. Normalization is the existing series
normalization (trim, case-insensitive).

Each suggestion is **out** when `release_date` is today or earlier, otherwise **upcoming**
(also upcoming when the date is unknown and `release_note` is set; unknown with no note
counts as out).

### Covers

When a known book is saved with a `cover_url` that differs from before, the server downloads
the image in the background with the existing cover fetcher (`BookMetadataFetcher.fetchCoverByUrl`:
no redirects, existing size and placeholder checks) and stores it in `cover_data`. The
frontend loads it from `GET /series-books/{id}/cover`, so the CSP (`img-src 'self'`) stays as
it is. With no cover yet, the card shows the same placeholder as a book without a cover.

### REST

All new routes need auth (deny by default).

- `GET /suggestions[?status=out|upcoming]`: suggestions grouped by series (see the panel
  below for the fields).
- `GET /series/books?name=`: all known books of one series, owned or not, each with `owned: true|false`.
- `PUT /series/books?name=`: upsert one known book by `number`. Body `{number, title,
  releaseDate, releaseNote, url, coverUrl}`; PUT = partial update as elsewhere (absent field
  unchanged, `null` clears).
- `DELETE /series-books/{id}`
- `GET /series-books/{id}/cover`

`series_name` is a query parameter, as with `/series?name=` (the router does not decode path segments).

**Series rename:** when a series is renamed through `PUT /series?name=` (or when the target
name already exists and is merged), its known books move to the new key. On a number clash,
the target's row wins.

### To buy panel

A **To buy** button in the header next to **Series** opens a panel the same way (one
panel open at a time). Sketch:

```
To buy                         [Filter series…]  (•) All ( ) Out now ( ) Upcoming
─────────────────────────────────────────────────────────────────────────────
[omslag]  PATH OF DRAGONS                                         2 to buy
 your    Shirtaloon · Books 1–4 · 1–3 finished
 latest   ┌────────┐ ┌────────┐
          │ omslag │ │ omslag │
          │        │ │        │
          └────────┘ └────────┘
          Book 5     Book 6
          The Trial  Excised Fate
          of Primacy UPCOMING 5 Jan 2027
          out 1 Sep 2026
─────────────────────────────────────────────────────────────────────────────
[omslag]  EXPEDITIONARY FORCE                                     2 to buy
 ...
```

- **Which series is meant** is made obvious by a header per series: the series name in
  large type, the author (the most common author among the user's books in the series), the
  computed status text from the series overview (as it reads there today), and the cover of
  the user's highest-numbered book in the series. Clicking the series name closes the panel
  and filters the library to that series (as in the series panel).
- Under the header, one card per suggestion in number order: cover, "Book N", title, and the
  date or note. Upcoming books get a visible **Upcoming** badge. With a `url`, the card links
  to the store in a new tab (`rel="noopener noreferrer"`).
- Series order: series with something out to buy first, then series with only upcoming
  books; within each group by name.
- Filter field on series name, and the All / Out now / Upcoming choice.
- The series panel gets a column "To buy" with the number of suggestions per series.
- Editing a known book: a small edit button on each card opens a dialog (number, title,
  date, note, store link, cover URL, delete). Adding one by hand: an "Add book" button
  in each series header.
- Frontend rules hold: no inline handlers (CSP), `el.hidden` for show and hide.

### MCP

- `list_purchase_suggestions` (optional `status`, optional `series`): the suggestions, grouped
  by series.
- `list_series_books` (`series`): all known books of a series, with `owned`.
- `upsert_series_book` (`series`, `number`, plus optional `title`, `releaseDate`,
  `releaseNote`, `url`, `coverUrl`): add or update by number.
- `delete_series_book` (`series`, `number`).

### Filling the lists

After the feature is merged, Claude fills the known books for the user's 61 followed series
(the same scope as the "latest released" update on 2026-12-15) through MCP or REST, with web
search, books that are out or announced after the user's highest number. That is a data step,
not part of the build.

## Builder's calls (decided here, the user can correct)

- Ownership is matched by series and number only, regardless of format: owning book 5 as
  e-book means it is not suggested as an audiobook.
- Unknown release date with no note counts as out.
- One known book per number; omnibus and box sets are not tracked.
- No dismiss state; delete instead.

## Tests

- Service: upsert by number, validation limits, suggestion matching (owned in another format,
  decimal numbers, case and whitespace in series names), out/upcoming split.
- REST and MCP: routes and tools, auth required, rename moves known books.
- JDBC: migration and repository against Postgres (in `JdbcFormatSeriesTest` or a sibling).
- Frontend static-scan tests stay green (CSP, auth).
- Anti-goal: `GET /books`, statistics, goals and CSV export are unchanged when known books exist.
