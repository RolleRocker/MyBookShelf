# Audible sync from the UI ("light as a feather")

*2026-12-18. Status: draft, not approved yet. Written to be picked up later. All UI text in
English, like the rest of the app.*

## Why

Today an Audible sync takes three manual steps: run `fetch()` code in the browser console on
audible.com (every library page and every year of purchase history), save two files, then run
`python -I scripts/audible_sync.py --export … --purchases … --apply`. The user wants one
**"Sync from Audible"** button in the MyBookShelf UI instead.

The hard constraint: **Audible must not be unhappy.** Audible's conditions of use forbid
robots, data mining and extraction tools. The account holds 900+ purchased books, so losing
it is not an acceptable risk. The sync must look and feel like a person opening their library
in a browser, and it should usually touch Audible **1–3 times** rather than the 40+ page loads
a full scrape takes today.

## Goals

- One button in the UI that leads through a short sync, with a **preview** before anything is
  written (the same dry run → apply model as `audible_sync.py`).
- The same results as `audible_sync.py`: new books created, `purchasedAt`, the `Audible Plus`
  tag, `Narrator:` tags, finished status, series shelves filled and ordered.
- **Incremental by default.** Only fetch what can have changed since the last sync.
- A hard request budget and a stop-at-first-sign-of-trouble rule (see "Feather rules").

## Non-goals

- **No audio, ever.** No downloads, no licence requests, no AAX/AAXC, no DRM.
- **No book detail pages (`/pd/…`)** in this feature. The "clickable tags" idea needs them and
  gets its own design that follows the same feather rules (only new books, one at a time,
  cached forever).
- No scheduled or background syncing. A sync only ever starts from a human click.
- No release radar (idea 4). It is a separate feature, and it must not use Audible either.

## Anti-goals

- **The MyBookShelf server never contacts audible.com.** No stored Audible password, cookie
  or token on the server, and no headless browser. Requests from the server would be bot
  traffic from a data-centre-like client, which is exactly what Audible watches for.
- **No weakening of CSRF / Origin checks.** `AuthMiddleware` and `LocalOnlyGuard` reject
  state-changing requests whose `Origin` is not the app itself. A design where audible.com
  POSTs straight to MyBookShelf would need that hole, so it is ruled out.
- No parallel requests to Audible, no retries, no polling.

## Feather rules (the contract every part must keep)

1. **Human-started only.** One click = at most one sync. The app shows when the last sync was
   and asks for confirmation if one already ran today.
2. **Runs in the user's own logged-in browser tab on audible.com**, with the user's normal
   session, IP and cookies, so the traffic is the same as browsing the library.
3. **Sequential, with a pause:** one request at a time, a random 2–4 s pause between requests.
4. **Incremental:** library sorted newest purchase first; stop as soon as a page holds a book
   the app already knows. Purchase history only for the current year (plus the previous year
   in January), stopping at the last known order date.
5. **Hard budget:** a quick sync stops after 5 requests, a full sync after 25, whatever happens.
6. **Stop on trouble, never retry:** any non-200 answer, a redirect to sign-in, a CAPTCHA or
   "unusual activity" page, or a page whose layout cannot be parsed ends the sync. The user
   sees what happened. Partial results can still be previewed.
7. **Full sync is rare.** It re-reads every library page to catch books finished on Audible
   long after they were bought. The UI offers it at most once a month, and only shows
   it when the user asks for it.
8. **Metadata only:** library rows and order rows. Covers come from the cover URL in the row
   and are downloaded once, for new books only, by the existing allowlisted downloader
   (`m.media-amazon.com` is already allowed).

Typical numbers: a quick sync after buying a book or two is **1 library page + 1 purchase-history
page = 2 requests**. A first full sync of ~900 books is ~19 library pages + one page or two
per year of history, about 30 requests spread over ~2 minutes. After that, full syncs are monthly at most.

## Approaches considered

- **A. Server fetches Audible** (with `audible-cli`/app API token or a stored cookie). One
  click, no copying. *Rejected:* breaks the anti-goal, keeps an Audible credential on the
  server, and is the "automated client" Audible's terms forbid.
- **B. Bookmarklet on audible.com POSTs directly to MyBookShelf.** *Rejected:* needs CORS and
  a cross-origin exception in the Origin/CSRF checks (and Chrome's Private Network Access
  preflight for a public page calling `127.0.0.1`).
- **C. Bookmarklet + clipboard hand-off + preview in the app.** *Chosen for phase 1.* The
  bookmarklet runs on audible.com and only reads; data crosses over through the clipboard;
  the app does everything else through its normal, same-origin API.
- **D. Small browser extension.** Same feather rules as C, but no clipboard step: the extension
  reads Audible in the user's tab and hands the result to the MyBookShelf tab through a
  content script (`window.postMessage` → same-origin `fetch`), so no CSRF exception is needed
  either. *Phase 2*, once C has proved the parsing and the server side. This is idea 5
  ("one-click Audible sync") from the 2026-12-16 brainstorm.

## Phase 1 flow (approach C)

1. The user clicks **Sync from Audible** (library toolbar). A dialog opens and shows the last
   quick and full sync dates and a *Quick / Full* choice (Full is disabled if a full sync ran within
   the last 30 days, with the date shown).
2. **Step 1 – Copy sync ticket.** The app fetches `GET /audible-sync/ticket` and copies it to
   the clipboard. The ticket is small JSON: `{mode, knownAsins (newest 50), lastOrderDate,
   years, budget}`.
3. **Step 2 – Run on Audible.** The dialog links to `https://www.audible.com/library/titles`
   (new tab). There the user clicks the **MyBookShelf sync** bookmarklet (installed once
   from a link in the dialog). The bookmarklet:
   - reads the ticket from the clipboard (`navigator.clipboard.readText()`; the click counts
     as the user gesture. If Chrome denies it, it falls back to a `prompt()` to paste into),
   - fetches pages by the feather rules, showing a small progress box on the page
     ("page 2 of max 5, stopping: known book found"),
   - writes a compact **snapshot** JSON back to the clipboard and says "Done, go back to
     MyBookShelf".
4. **Step 3 – Preview.** Back in the app, the user clicks **Paste result**. The app POSTs the
   snapshot to `POST /audible-sync/preview` and shows: new books (with covers), updates
   (purchase date, Plus tag, finished), series shelves that will grow, ambiguous titles
   that are skipped, and anything the bookmarklet stopped on.
5. **Step 4 – Apply.** **Apply** POSTs the same snapshot to `POST /audible-sync/apply`, which
   is idempotent (applying twice changes nothing the second time) and records the sync state.

Sorting: the bookmarklet requests the library newest purchase first. *To verify when
building:* the exact sort parameter on `/library/titles` (believed to be
`sortBy=PURCHASE_DATE.dsc`) and that `pageSize=50` still works. If no sort by purchase
date exists, a quick sync falls back to "read pages until a whole page holds only known
ASINs", which costs about one page more.

### Snapshot format (bookmarklet → app)

```json
{
  "version": 1,
  "mode": "quick",
  "fetchedAt": "2026-12-18T18:40:00Z",
  "requests": 2,
  "stoppedBecause": "known-book",
  "books": [
    {"asin": "B0…", "title": "…", "authors": ["…"], "narrators": ["…"],
     "series": "Cradle , Book 12", "finished": false, "cover": "https://m.media-amazon.com/…"}
  ],
  "purchases": [{"asin": "B0…", "date": "2026-12-08"}]
}
```

This is the same data as today's `--export` / `--purchases` files, merged into one document,
so the parsing in the bookmarklet is the existing console code (rows in
`.adbl-library-content-row`, finished = `#time-remaining-finished-<ASIN>` not inside
`.bc-pub-hidden`, ASIN from the row's `/pd/` link). Limits: max 1,000 books, 2,000 purchases,
1 MB body. Every field is validated server-side like any other input, since the clipboard is
untrusted.

## Server side (hexagonal)

- **Domain:** `AudibleSyncService` in `domain/service` holds the logic now in
  `audible_sync.py` (matching by ASIN, then title, then `Narrator:` tag; Plus tag; finished;
  creates; series shelves). It goes through `BookService` for every write, so validation,
  enrichment and date rules stay in one place. Input model `AudibleSnapshot`, output model
  `AudibleSyncPlan` (the preview), which `apply` executes.
- **New field `Book.asin`** (nullable, `ADD COLUMN IF NOT EXISTS asin`, indexed). Today
  matching is by title, which is fragile and is also why there is no cheap "do I already
  know this book?" check. The first sync after the migration backfills `asin` on books it
  matches by title. After that, matching and the "stop at known book" rule use ASIN.
- **New table `audible_sync_state`** (one row per user): `last_quick_sync_at`,
  `last_full_sync_at`, `last_order_date`, `last_result` (short JSON summary). This drives
  the ticket and the "already synced today" / "full sync once a month" checks.
- **Routes** (all authenticated, same-origin; deny-by-default stays):
  - `GET /audible-sync/ticket?mode=quick|full`
  - `POST /audible-sync/preview` → plan (writes nothing)
  - `POST /audible-sync/apply` → result, updates sync state
  - `GET /audible-sync/state`
- **MCP:** a read-only `get_audible_sync_state` tool is enough. MCP must not start a sync,
  because a sync needs the human in the browser anyway.
- **Bookmarklet source** lives in `static/audible-sync-bookmarklet.js` (readable, tested),
  minified into the `javascript:` link in the dialog. It does not run in the app's pages, so
  the CSP is unchanged.

## Builder's calls (decided here, the user can correct)

- **Finish dates:** Audible does not give a finish date. An imported "finished" book gets
  `readStatus = FINISHED` with `finishedAt = null` (unknown) instead of today, so old
  books do not count toward this year's goal and monthly chart. This needs an import path in
  `BookService` that skips the date auto-fill. This also fixes the known issue found in
  `audible_sync.py` on 2026-12-16. Goal progress already falls back to `createdAt`, which
  should change to "unknown finish date doesn't count" (separate small change, see Open
  questions).
- **Books removed from Audible** (returned or left Plus) are only reported, never deleted,
  as today.
- **Quick sync does not refresh finished status of old books.** That is what full sync is for.
  The user usually marks finished in MyBookShelf anyway.
- `scripts/audible_sync.py` stays as a fallback until phase 1 has been used a few times, then
  it is removed (its logic lives on in `AudibleSyncService`).

## Second button: Audible Plus check (idea, not designed yet)

*Added 2026-12-28. The user is still thinking about the questions below. Nothing here is
decided or approved, except what is listed under "What the user asked for".*

### What the user asked for

- A second sync button that checks which `Audible Plus` titles are still accessible and
  automatically removes the ones that are not.
- Why: titles that can no longer be played would become noise in the library.

This would change the rule under "Builder's calls" that books that left Plus are only reported,
never deleted. That rule stands until the questions here are answered.

### What we know (live data, 2026-12-28)

- 248 books have the `Audible Plus` tag: 148 want to read, 76 reading, 24 finished. None has a
  rating or a review.
- The tag really means "no purchase found", so a gift, for example, may carry it by mistake.
- Books are matched by title today, which is too uncertain for deleting. `Book.asin` has to be
  in place first.
- The whole library is about 19 pages, so a check fits in the full-sync budget of 25 requests.

### Questions for the user

1. What should happen to a title that is no longer accessible when you have **started it (76) or
   finished it (24)**? Deleting it also takes it out of the reading history and statistics.
   Is a finished book noise too, or only the unread ones?
2. Does it have to be **deleted**, or is it enough that it no longer shows in the library?
   Hiding or marking can be undone if the title comes back to Plus; deleting can't.
3. Should it happen **entirely without asking**, or after one look at a list of what will go?
   The normal sync shows a preview before it writes anything.

### To find out before building

- Does Audible drop inaccessible titles from the library list, or keep them with a marking?
  The whole check depends on this. It needs one look at a library page in the user's browser.

### Proposed safety rule (not confirmed by the user)

- Remove nothing unless the whole check succeeded. A sign-in page, a layout that can't be read
  or a half-read list must never make books look gone.

## Open questions

- The numbers don't add up: a full sync stops after 25 requests (feather rule 5), but the first
  one is estimated at about 30. Raise the budget or split the first sync.
- Library sort parameter for newest purchase first (see above). Does the library page show a
  purchase date per row? If so, purchase history might only be needed for the first full sync.
- Does audible.com's own CSP block bookmarklets in current Chrome? (Bookmarklets are usually
  exempt. If they are blocked, phase 2's extension becomes phase 1.)
- Should goal progress ignore finished books with no `finishedAt`, instead of falling back
  to `createdAt`?
- audible.com vs audible.co.uk etc.: the user's account is on audible.com. The bookmarklet
  works on whichever Audible host it runs on, and the snapshot records which one.

## Tests

- `AudibleSyncService`: everything `audible_sync.py` does today (ported cases), ASIN
  backfill, ASIN-first matching, idempotent apply, finished without date, limits and
  validation on hostile snapshots (oversized, bad dates, non-allowlisted cover hosts).
- REST: auth required, Origin checks unchanged (a cross-origin POST to `/audible-sync/apply`
  is still rejected), preview writes nothing.
- JDBC: migration (`asin`, `audible_sync_state`) in `JdbcFormatSeriesTest` or a sibling.
- Bookmarklet: run in Node against saved HTML fixtures of a library page and a purchase-history
  page (like `FrontendSortTest`): parsing, stop-at-known-book, budget cap, stop on a sign-in
  redirect, and **no request is ever made in parallel** (a fake `fetch` records timing).
- Frontend static-scan tests stay green (CSP, auth).
