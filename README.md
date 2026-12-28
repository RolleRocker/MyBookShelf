# MyBookShelf

A personal bookshelf REST API built from scratch in Java 17 using only `java.net.ServerSocket` — no Spring, no Javalin, no frameworks. The HTTP server, routing, request parsing, and response writing are all hand-built. Includes a vanilla HTML/CSS/JS frontend and automatic book enrichment via the Open Library API.

## Features

- **Framework-free HTTP server** — built on raw `ServerSocket` with a 64-thread worker pool, per-IP connection cap and a whole-request read deadline
- **Full CRUD REST API** for managing books with filtering by genre, read status, format, series, subject and title/author search
- **Open Library + Google Books integration** — add a book by ISBN and metadata (title, author, publisher, page count, subjects, cover image) is fetched automatically in the background. Falls back to Google Books API if Open Library returns no data
- **Cover image storage** — covers downloaded (Open Library, Google Books, Audible) and stored as binary data in PostgreSQL; book lists never load the image bytes
- **ISBN barcode scanner** — scan a book's barcode with your device camera to add it instantly
- **Custom shelves / collections** — create named shelves with colors, descriptions, and notes; drag-and-drop books between shelves; per-shelf sorting and stats
- **Vanilla JS frontend** — dark antiquarian-library-themed UI with ISBN input, filter tabs, sort dropdown, search bar, inline editing, star ratings, and a sidebar for shelf management
- **Half-star ratings** — rate books from 0.5 to 5.0 in 0.5 increments with Letterboxd-style hover interaction
- **Reading progress** — track a percentage (0-100) for books currently being read
- **Start/finish dates** — track when you started and finished reading each book (YYYY-MM-DD)
- **Yearly reading goals** — set a target number of books per year with live progress tracking, pace calculations, and on-track indicators
- **Book reviews/notes** — add personal notes or reviews to any book
- **Formats and series** — mark books as audiobook, e-book or print; track series name and number (decimals like 2.5 allowed) and sort by series
- **Purchase dates** — `purchasedAt` per book, sortable (newest purchases first, undated last)
- **Series overview** — per series: what you own, how far you've read, and hand-entered latest/upcoming releases and notes
- **Purchase suggestions ("To buy")** — known books of your series that you don't own yet, split into out now and upcoming
- **Audible sync** — `scripts/audible_sync.py` imports and updates audiobooks from an Audible library export and purchase history
- **MCP integration** — query your bookshelf, add and update books, manage shelves and reading goals, and maintain series data from Claude Code via natural language ("Do I have Dune?", "What should I buy next?")
- **Dockerized** — single `docker compose up` to run the app and database together
- **Authentication** — hand-built JWT (HMAC-SHA256) with `iss`/`aud` claims and `alg` header validation + PBKDF2 password hashing; browser sessions in an HttpOnly cookie; optional Google OAuth (Sign in with Google). Deny by default: only health, auth config, static files and cover images are public. A no-login **dev mode** for local use
- **Reading statistics** — total books, by-status/by-genre breakdowns, average rating, pages read, finished-by-month, top authors
- **CSV import/export** — export your library as CSV, import from MyBookShelf or Goodreads format
- **Subject filtering & pagination** — `?subject=` query param, backward-compatible paginated responses
- **Security hardening** — security headers (CSP, X-Frame-Options, nosniff), CSRF checks, login rate limiting, slowloris protection, SSRF allowlist for image downloads (checked on every redirect), Transfer-Encoding rejection, CRLF sanitization, input length limits, CSV formula injection defense
- **Hexagonal architecture** — domain layer has zero infrastructure dependencies; the layering is enforced by `ArchitectureTest`
- **718 automated tests** covering the full API surface, shelves, goals, series, suggestions, MCP protocol, auth, HTTP hardening, the frontend's rules, and the real PostgreSQL repositories

## Tech Stack

| Layer | Technology |
|-------|-----------|
| Language | Java 17 |
| HTTP Server | `java.net.ServerSocket` (hand-built) |
| JSON | Gson 2.11 |
| Database | PostgreSQL 16 |
| Connection Pool | HikariCP 5.1 |
| Build | Gradle 8 + Shadow plugin |
| Container | Docker + Docker Compose |
| Frontend | Vanilla HTML / CSS / JS |
| Barcode Scanning | zbar-wasm (WebAssembly) |
| Book Enrichment | Open Library API + Google Books API (fallback) |
| Logging | SLF4J + Logback |
| Tests | JUnit 5 + `java.net.HttpClient`, Testcontainers (PostgreSQL), Node (frontend sort tests) |

## Getting Started

### Prerequisites

- **Java 17+** and **Gradle** (for building from source), or
- **Docker** and **Docker Compose** (recommended)

### Run with Docker (recommended)

```bash
git clone https://github.com/RolleRocker/MyBookShelf.git
cd MyBookShelf
docker volume create mybookshelf_pgdata   # first time only: holds your books
docker compose up --build
```

The app will be available at **http://localhost:8080**.

The database volume is *external*, so `docker compose down -v` can't delete your books. To wipe them deliberately: `docker compose down && docker volume rm mybookshelf_pgdata`.

### Run from source

Needs PostgreSQL on `localhost:5432` (e.g. `docker compose up -d db`):

```bash
./gradlew run
```

### Local dev mode (no login)

For local use you can turn login off. Dev mode only listens on `127.0.0.1`, so other machines can't reach it.

```bash
# Docker: same database as normal mode, port published on 127.0.0.1 only
docker compose -f docker-compose.yml -f docker-compose.dev.yml up --build -d

# From source (needs PostgreSQL on localhost:5432)
./gradlew runDev
```

The UI shows a **Dev mode** badge and skips the login page, and `/mcp` works without a key. Because there is no login, dev mode only accepts requests addressed to `localhost`/`127.0.0.1` and rejects cross-origin browser requests (`Origin` must match), so websites you visit can't use your browser to read or change your library. To switch back, run the normal `docker compose up --build -d`. Never set `AUTH_DISABLED=true` on a server other people can reach.

### Run tests

```bash
./gradlew test
```

689 of the 718 tests use in-memory repositories (no database needed). 29 JDBC tests run the real migrations and repositories against PostgreSQL via Testcontainers and are skipped when Docker is unavailable; `FrontendSortTest` is skipped without Node. 10 integration tests (live Open Library) are excluded from the default run.

## API Reference

### Endpoints

| Method | Path | Description | Status |
|--------|------|-------------|--------|
| `GET` | `/books` | List all books. Supports `?genre=`, `?readStatus=`, `?format=`, `?series=`, `?search=`, `?subject=`, `?sort=` (`title`, `author`, `rating`, `created`, `series`, `purchased`, each `,asc`/`,desc`), `?page=`, `?size=` | `200` |
| `POST` | `/books` | Add a new book | `201` |
| `GET` | `/books/{id}` | Get a book by ID | `200` |
| `PUT` | `/books/{id}` | Partial update (only sent fields change) | `200` |
| `DELETE` | `/books/{id}` | Delete a book | `204` |
| `GET` | `/books/isbn/{isbn}` | Look up a book by ISBN | `200` |
| `POST` | `/books/re-enrich` | Re-enrich all ISBN books from Open Library (3 s between books) | `202` |
| `GET` | `/books/stats` | Reading statistics (totals, averages, distributions) | `200` |
| `GET` | `/books/export` | Export all books as CSV | `200` |
| `POST` | `/books/import` | Import books from CSV (MyBookShelf or Goodreads format) | `200` |
| `GET` | `/books/{id}/cover` | Serve cover image (public) | `200`, `304` |
| `GET` | `/shelves` | List all shelves (with book counts and cover IDs) | `200` |
| `POST` | `/shelves` | Create a new shelf | `201` |
| `GET` | `/shelves/{id}` | Get a shelf with its books and stats | `200` |
| `PUT` | `/shelves/{id}` | Update a shelf | `200` |
| `DELETE` | `/shelves/{id}` | Delete a shelf | `204` |
| `PUT` | `/shelves/reorder` | Reorder shelves by position | `200` |
| `POST` | `/shelves/{id}/books` | Add a book to a shelf | `201` |
| `PUT` | `/shelves/{id}/books/reorder` | Reorder books within a shelf | `200` |
| `DELETE` | `/shelves/{id}/books/{bookId}` | Remove a book from a shelf | `204` |
| `GET` | `/goals` | List all reading goals (with progress) | `200` |
| `POST` | `/goals` | Create a new reading goal | `201` |
| `GET` | `/goals/{year}` | Get a specific year's goal with progress | `200` |
| `PUT` | `/goals/{year}` | Update goal target | `200` |
| `DELETE` | `/goals/{year}` | Delete a reading goal | `204` |
| `POST` | `/auth/register` | Register a new user (returns JWT). `403` when registration is closed | `201` |
| `POST` | `/auth/login` | Login with credentials (returns JWT) | `200` |
| `POST` | `/auth/google` | Login with Google ID token | `200`/`201` |
| `POST` | `/auth/logout` | Clear the browser session cookie | `204` |
| `GET` | `/auth/config` | Returns `{googleClientId, registrationOpen, authRequired}` for frontend | `200` |
| `GET` | `/health` | Health check (public) | `200` |
| `GET` | `/series` | Series overview (`?status=active`) | `200` |
| `GET` | `/series?name=` | One series overview | `200` |
| `PUT` | `/series?name=` | Set latestReleased/upcoming/notes/checkedAt for a series | `200` |
| `GET` | `/suggestions` | Purchase suggestions: known unowned books of series you read (`?status=out\|upcoming`, `?series=`) | `200` |
| `GET` | `/series/books?name=` | Known books of one series, with `owned` flag | `200` |
| `PUT` | `/series/books?name=` | Add/update a known book by `number` (`title, releaseDate, releaseNote, url, coverUrl`) | `200` |
| `DELETE` | `/series-books/{id}` | Remove a known book | `204` |
| `GET` | `/series-books/{id}/cover` | Serve known book's cover (public) | `200`, `304` |
| `POST` | `/mcp` | MCP Streamable HTTP endpoint (JSON-RPC). Requires JWT or `MCP_API_KEY` | `200` |

### Authentication for API clients

Outside dev mode, the examples below need a token. Log in and copy `token` from the response (valid for 24 hours):

```bash
curl -X POST http://localhost:8080/auth/login \
  -H "Content-Type: application/json" \
  -d '{"username": "you", "password": "your-password"}'

TOKEN=<token from the response>
```

On a new install, create the first account with `POST /auth/register` (same body). In dev mode no token is needed; leave out the `Authorization` header.

### Create a book

```bash
curl -X POST http://localhost:8080/books \
  -H "Authorization: Bearer $TOKEN" \
  -H "Content-Type: application/json" \
  -d '{
    "title": "Dune",
    "author": "Frank Herbert",
    "genre": "Science Fiction",
    "isbn": "9780441013593",
    "readStatus": "READING"
  }'
```

If an ISBN is provided, Open Library enrichment runs in the background — publisher, page count, subjects, and cover image are filled in automatically.

### Add by ISBN only

```bash
curl -X POST http://localhost:8080/books \
  -H "Authorization: Bearer $TOKEN" \
  -H "Content-Type: application/json" \
  -d '{
    "isbn": "9780441013593",
    "readStatus": "WANT_TO_READ"
  }'
```

Title and author are optional when ISBN is provided. They will be fetched from Open Library.

### Partial update

```bash
curl -X PUT http://localhost:8080/books/{id} \
  -H "Authorization: Bearer $TOKEN" \
  -H "Content-Type: application/json" \
  -d '{"rating": 5, "readStatus": "FINISHED"}'
```

Only fields present in the request body are updated, and only those are written to the database, so an edit never overwrites something enrichment or another tab saved in the meantime. Send `null` to clear a field. The response is the book as stored after the update.

### Error responses

| Code | Meaning |
|------|---------|
| `400` | Missing required fields, invalid JSON, rating not 0.5-5.0, bad ISBN format, invalid dates |
| `401` | Missing or invalid JWT token on protected endpoint |
| `403` | Registration closed, cross-origin write, or (dev mode) a non-localhost `Host` or foreign `Origin` |
| `404` | Book, cover, shelf, goal or series not found |
| `405` | HTTP method not supported on this route |
| `408` | The whole request was not received within 30 s |
| `409` | Duplicate reading goal for a year, duplicate username |
| `413` | Request body over 10 MB (5 MB for `POST /books/import`) |
| `429` | Too many login/registration attempts (with `Retry-After`) |
| `503` | Too many connections from one client, or server busy |

All errors are JSON: `{"error": "message"}`.

## Data Model

| Field | Type | Notes |
|-------|------|-------|
| `id` | UUID | Auto-generated |
| `title` | String | Required (optional if ISBN provided) |
| `author` | String | Required (optional if ISBN provided) |
| `genre` | String | Optional |
| `rating` | Number | 0.5-5.0 in 0.5 increments (0 = not rated) |
| `isbn` | String | 10 or 13 digits |
| `readStatus` | Enum | `WANT_TO_READ`, `READING`, `FINISHED`, `DNF` |
| `readingProgress` | Integer | 0-100, only for `READING` status |
| `publisher` | String | Auto-filled from Open Library |
| `publishDate` | String | Auto-filled from Open Library |
| `pageCount` | Integer | Auto-filled from Open Library |
| `subjects` | List | Auto-filled from Open Library |
| `review` | String | Personal notes/review |
| `startedAt` | String | Start date (YYYY-MM-DD) |
| `finishedAt` | String | Finish date (YYYY-MM-DD) |
| `purchasedAt` | String | Purchase date (YYYY-MM-DD, not in the future; null = unknown or not bought) |
| `format` | Enum | `AUDIOBOOK`, `EBOOK`, `PRINT`, or null |
| `series` | String | Series name (max 200; blank becomes null) |
| `seriesNumber` | Number | Position in the series, 0–9999, decimals allowed (e.g. 2.5) |
| `coverUrl` | String | Where the cover came from; changing it downloads the new cover (allowlisted hosts only) |
| `createdAt` | String | ISO-8601 timestamp, set by the server |

Audible imports use subject tags: `Narrator: <name>`, and `Audible Plus` for titles included with the membership but not bought.

## Architecture

The project follows **hexagonal architecture** (ports & adapters). The domain layer has zero dependencies on infrastructure — all external concerns are behind interfaces.

```
domain/          Pure business logic, entities, and port interfaces (zero framework imports)
adapter/in/      Inbound adapters: HTTP controllers, MCP endpoint
adapter/out/     Outbound adapters: persistence, enrichment, auth
framework/       Hand-built HTTP infrastructure (ServerSocket, Router, middleware)
```

### Project Structure

```
src/main/java/com/bookshelf/
├── App.java                              # Composition root: wires all layers, routes and public-route config
├── domain/
│   ├── model/                            # Book, BookFormat, ReadStatus, Shelf, ReadingGoal, User, BookMetadata,
│   │                                     # Series, SeriesBook, SeriesOverview, SeriesBookView, SuggestionGroup, GoogleIdentity
│   ├── port/out/                         # Outbound ports: Book/Shelf/Goal/User/Series/SeriesBook repositories,
│   │                                     # BookEnricher, BookMetadataFetcher, SeriesBookCoverLoader,
│   │                                     # TokenService, PasswordHasher, GoogleIdentityVerifier
│   ├── service/                          # BookService (book rules), SeriesService, SeriesBookService
│   └── exception/                        # BookValidationException, Duplicate*Exception, SeriesNotFoundException
├── adapter/
│   ├── in/http/                          # Book, BookStats, BookCsv, Shelf, Goal, Auth, Series, SeriesBook controllers;
│   │                                     # ControllerUtils, GsonFactory
│   ├── in/mcp/                           # McpController (JSON-RPC), McpToolHandler, McpBookTools, McpShelfTools, McpGoalTools (19 tools)
│   ├── out/persistence/                  # Jdbc*Repository (PostgreSQL), InMemory*Repository (tests),
│   │                                     # BookRowMapper, ShelfBookSort, DatabaseConfig (HikariCP + migrations)
│   ├── out/enrichment/                   # OpenLibraryClient (+ Google Books fallback, SSRF-checked image downloads),
│   │                                     # BookEnrichmentService (async), SeriesBookCoverService
│   └── out/auth/                         # JwtUtil, PasswordUtil + Pbkdf2PasswordHasher, GoogleTokenVerifier
└── framework/http/                       # Hand-built HTTP layer
    ├── HttpServer.java, Router.java, RequestParser.java, ResponseWriter.java
    ├── HttpRequest.java, HttpResponse.java, StaticFileHandler.java, RequestLogger.java
    ├── AuthMiddleware.java, SessionCookie.java, LocalOnlyGuard.java   # auth, cookies, dev-mode guard
    ├── RateLimiter.java, DeadlineInputStream.java                     # login rate limit, slowloris deadline
    └── RequestTooLargeException.java

src/test/java/com/bookshelf/
├── BookApiTest, ShelfApiTest, GoalApiTest, SeriesApiTest, SuggestionsApiTest   # REST API end to end
├── BookMetadataTest                      # metadata parsing, Google Books, enrichment rules
├── McpTest                               # MCP JSON-RPC protocol and all tools
├── AuthApiTest, GoogleAuthApiTest, GoogleSignupRaceTest, RegistrationTest,
│   CookieSessionTest, JwtClaimsTest, JwtUtilTest, PasswordUtilTest,
│   LoginSecurityTest, AuthMiddlewareTest                            # authentication and route protection
├── DevModeTest                           # AUTH_DISABLED: no login, loopback-only, DNS rebinding/CSRF guard
├── FrontendAuthTest, FrontendUiTest, ContentSecurityPolicyTest      # static scans of static/
├── FrontendSortTest                      # runs app.js sort functions in Node (skipped without Node)
├── ArchitectureTest                      # hexagonal dependency rules
├── domain/service/                       # BookService, SeriesService, SeriesBookService unit tests
├── adapter/out/enrichment/               # enrichment queue, cover downloads and redirects, series covers
├── adapter/out/persistence/              # JDBC against PostgreSQL (Testcontainers), in-memory series books
├── framework/http/                       # CSRF, rate limiter, slowloris limits, cookies, dev guard, request log
└── OpenLibraryTest                       # live Open Library API (excluded from default run)

static/
├── index.html, style.css                 # Page and dark antiquarian theme
├── app.js                                # Library, shelves, series, To buy, stats, barcode scanner
└── lib/zbar-wasm.js                      # Vendored barcode scanning library (WebAssembly)

scripts/
├── backup_db.ps1                         # Database backup to one compressed file (Windows)
├── audible_sync.py                       # Sync with an Audible export + purchase history (dry run by default)
└── migrate_format_series.py              # One-time migration from subject tags to format/series fields
```

### Key Design Decisions

- **No frameworks** — the HTTP layer is built from `ServerSocket` up, as a learning exercise
- **PUT = partial update** — only fields in the request body are changed; missing fields are left alone
- **Enrichment is best-effort** — POST returns immediately; metadata arrives asynchronously
- **User data wins** — Open Library enrichment only fills `null` fields, never overwrites user-provided values
- **Covers in the database** — stored as `BYTEA` in PostgreSQL, not on the filesystem. List queries leave the bytes out; `/books/{id}/cover` reads one image. Covers carry an `ETag` and `Cache-Control: no-cache`, so the browser keeps them and gets an empty `304` until a cover is replaced
- **Book rules in one place** — validation, rating scale and status dates live in `BookService`; the REST API and CSV import both go through it
- **Sorting and pagination in memory** — the controller filters, sorts and slices in Java; the library is small enough
- **Duplicate ISBNs allowed** — a user may own multiple copies; `findByIsbn` returns the oldest

## Environment Variables

| Variable | Default | Description |
|----------|---------|-------------|
| `DB_HOST` | `localhost` | PostgreSQL host |
| `DB_PORT` | `5432` | PostgreSQL port |
| `DB_NAME` | `bookshelf` | Database name |
| `DB_USER` | `bookshelf` | Database user |
| `DB_PASS` | `bookshelf` | Database password |
| `APP_PORT` | `8080` | Server listen port |
| `GOOGLE_BOOKS_API_KEY` | *(none)* | Optional — raises Google Books API quota |
| `JWT_SECRET` | *(random)* | HMAC-SHA256 secret for JWT tokens. Random if not set (tokens won't survive restarts) |
| `GOOGLE_CLIENT_ID` | *(none)* | Google OAuth client ID. Enables "Sign in with Google" on login page |
| `MCP_API_KEY` | *(none)* | Static bearer key accepted on `POST /mcp` only (for MCP clients). Unset = `/mcp` needs a user JWT |
| `AUTH_DISABLED` | `false` | `true` = local dev mode: no login anywhere. Listens on 127.0.0.1 unless `BIND_ADDRESS` is set |
| `BIND_ADDRESS` | *(all interfaces)* | Interface to listen on. Defaults to `127.0.0.1` when `AUTH_DISABLED=true` |
| `REGISTRATION_ENABLED` | `false` | `true` lets anyone create an account. When `false`, only the first account can be created (password or Google) |

## Testing

```bash
# Run all tests (718; JDBC tests need Docker, FrontendSortTest needs Node)
./gradlew test

# Run integration tests (10 tests, requires network)
./gradlew integrationTest

# Run a single test class
./gradlew test --tests "com.bookshelf.BookApiTest"

# Run a single test method
./gradlew test --tests "com.bookshelf.BookApiTest.testT01_createAndRetrieveBook"
```

API tests start the server on a random port using `new ServerSocket(0)` with in-memory repositories, so they need no database. The JDBC tests start a throwaway `postgres:16-alpine` container through Testcontainers.

**Test coverage includes:**
- CRUD operations (create, read, update, delete) for books and shelves
- ISBN lookup and duplicate handling
- Genre and read status filtering, search, subject filtering, sorting, pagination
- Half-star ratings (0.5–5.0 in 0.5 increments)
- Start/finish date tracking and auto-fill on status change
- Reading statistics and CSV import/export
- Reading goals — CRUD, progress computation, pace tracking
- Custom shelves — CRUD, book assignment, reordering, stats, edge cases
- Authentication — register, login, JWT validation, protected endpoints, Google OAuth
- MCP JSON-RPC protocol and all 19 tools
- Series overview, known series books and purchase suggestions
- Formats, series numbers and purchase dates, including through CSV
- Partial updates writing only the changed fields (concurrent edits and enrichment survive)
- Input validation (missing fields, bad JSON, invalid rating/ISBN, field length limits, whitespace-only rejection)
- HTTP method restrictions (405)
- HTTP parsing edge cases (Transfer-Encoding rejection, unsupported HTTP versions)
- Edge cases (concurrent creates, null field clearing, ISBN-10 with trailing X, empty subjects, pagination boundaries, CSV formula injection)
- Open Library enrichment (metadata, covers, re-enrichment on ISBN change)
- Google Books fallback enrichment and response parsing
- User-provided fields preserved during enrichment
- HTTP hardening: CSRF, login rate limiting, slowloris limits, dev-mode Host/Origin checks
- Frontend rules (CSP, no token in JavaScript, UI regressions, every sort option)

## Claude MCP Integration

MyBookShelf exposes an MCP (Model Context Protocol) endpoint at `POST /mcp` using the Streamable HTTP transport. This lets Claude Code query your bookshelf via natural language — "Do I have Dune?", "What am I currently reading?", "Show me all my sci-fi books." — add books, change read status and ratings, organize shelves, set reading goals, and keep the series and purchase-suggestion data up to date.

### Prerequisites

- The bookshelf server must be running (`./gradlew run` or `docker compose up --build -d`)
- In dev mode (`AUTH_DISABLED=true`) `/mcp` needs no key. Otherwise `POST /mcp` requires authentication. Set the same `MCP_API_KEY` for the server (e.g. in `.env`) and in the environment Claude Code runs in (generate one with `openssl rand -hex 32`)

### Configuration

The project includes a `.mcp.json` that Claude Code reads automatically:

```json
{
  "mcpServers": {
    "bookshelf": {
      "type": "http",
      "url": "http://127.0.0.1:8080/mcp",
      "headers": {
        "Authorization": "Bearer ${MCP_API_KEY:-}"
      }
    }
  }
}
```

If your server runs on a different port or host, update the URL accordingly. Use `127.0.0.1` rather than `localhost`: Docker publishes the port on IPv4 loopback only, and a client that resolves `localhost` to `::1` first gets "connection refused".

### Available Tools

| Tool | What you can ask |
|------|-----------------|
| `check_book` | "Do I have Dune?" / "Do I own anything by Le Guin?" |
| `search_books` | "Which Herbert books are on my shelf?" |
| `list_books` | "What am I currently reading?" / "Show me my fantasy books" |
| `get_book_by_isbn` | "What's the book with ISBN 9780441013593?" |
| `get_bookshelf_stats` | "How many books do I have?" / "Give me a summary of my shelf" |
| `list_series` | "Which series am I in the middle of?" |
| `update_series` | "Note that book 5 of Cradle comes out in May" |
| `list_purchase_suggestions` | "What should I buy next?" / "What's coming out soon?" |
| `list_series_books` | "Which Expanse books exist, and which do I own?" |
| `add_book` | "Add Dune by Frank Herbert, I want to read it" |
| `update_book` | "I finished Unsouled today, 4.5 stars" |
| `list_shelves` | "Which shelves do I have?" / "What's on my Dune shelf?" |
| `save_shelf` | "Create a shelf called Beach reads" / "Rename it to Summer 2027" |
| `add_to_shelf`, `remove_from_shelf` | "Put Dune on Beach reads" / "Take it off again" |
| `list_goals` | "Am I on track with my reading goal?" |
| `set_goal` | "Set my goal for 2027 to 40 books" |
| `upsert_series_book` | "Add book 4 of Defiance of the Fall, out 2027-03-01" |
| `delete_series_book` | "Remove book 9 from that series" |

## Database backup

```powershell
powershell -NoProfile -ExecutionPolicy Bypass -File scripts\backup_db.ps1
```

Saves the whole database, covers included, as `bookshelf-auto-<date>-<time>.dump` in `%USERPROFILE%\MyBookShelf-backups` (`-BackupDir` changes the folder). The db container must be running. Each backup is read back and checked before it is kept, the newest 14 are kept (`-Keep`), and other files in the folder are never touched. Results go to `backup.log` in the same folder. The file includes the users table with its password hashes, so keep it private. The script's header says how to restore.

## Audible sync

`scripts/audible_sync.py` keeps audiobooks in step with Audible: it fills `purchasedAt`, marks Audible Plus titles, marks books finished on Audible, creates missing audiobooks, and completes shelves named after a series. It talks to the REST API without logging in, so run the server in dev mode (`--base` sets the URL, default `http://127.0.0.1:8080`). It is a dry run unless you pass `--apply`, and running it twice changes nothing the second time.

```bash
python -I scripts/audible_sync.py --export library.json --purchases purchases.txt          # dry run
python -I scripts/audible_sync.py --export library.json --purchases purchases.txt --apply  # write
```

The script's docstring explains how to produce both input files in a logged-in browser.

## License

This project is for personal use and learning purposes.
