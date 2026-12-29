---
paths:
  - "src/main/java/com/bookshelf/**/*Series*"
  - "src/main/java/com/bookshelf/**/Suggestion*"
  - "src/main/java/com/bookshelf/adapter/in/mcp/**"
  - "src/test/java/com/bookshelf/**/*Series*"
  - "src/test/java/com/bookshelf/Suggestions*"
---

# Series overview & purchase suggestions

- **Series overview** — `series` table (hand-entered latestReleased/upcoming/notes/checkedAt, keyed by `LOWER(TRIM(name))`); `SeriesService` computes the overview from books + that row. REST `GET /series[?status=active]`, `GET/PUT /series?name=` (name is a query param: the router doesn't decode path segments). MCP `list_series`/`update_series`
- **Purchase suggestions** — `series_book` table holds hand-entered known books per series (number, title, releaseDate/releaseNote, url, coverUrl + cover BYTEA); they are NOT `Book`s and never show in `/books`, stats or CSV. A known book is "owned" when the library has a book of that series with the same `seriesNumber`; suggestions are the unowned ones of series you have books in, `upcoming` = future releaseDate (or note without date). Routes: `GET /suggestions[?status=out|upcoming][&series=]`, `GET|PUT /series/books?name=`, `DELETE /series-books/{id}`, public `GET /series-books/{id}/cover`. Cover download only via `BookMetadataFetcher.fetchCoverByUrl` (SSRF allowlist)
