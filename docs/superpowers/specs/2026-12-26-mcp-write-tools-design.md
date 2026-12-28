# MCP write tools: books, shelves and goals

Status: approved 2026-12-26. Part 1 (books) first; parts 2 and 3 follow in their own PRs.

## Goal

Claude can do through MCP what the app can do: add books, change read status, rating and similar
fields, manage shelves, and set reading goals. The same rules apply as in the app.

**Not included:** deleting books, shelves or goals. That is done in the app, where you see what
disappears. Taking a book off a shelf is allowed, since the book itself stays.

## Approaches

1. **Go through domain services (chosen).** `BookService` already holds the book rules. Shelf and
   goal rules sit in the REST controllers and move to `ShelfService` and `GoalService`, so REST and
   MCP share them.
2. MCP calls the REST controllers: no rules move, but one inbound adapter then depends on another's
   request and response format.
3. Copy the rules into MCP: quick, but the copies drift apart.

## Tools

| Part | Tool | Does |
|------|------|------|
| 1 | `add_book` | Adds a book by title + author, or ISBN alone |
| 1 | `update_book` | Changes status, rating, progress, dates, review, format, series |
| 2 | `list_shelves` | Lists shelves, or the books on one shelf |
| 2 | `save_shelf` | Creates a shelf, or changes name, description, notes, color |
| 2 | `add_to_shelf`, `remove_from_shelf` | Puts a book on a shelf or takes it off |
| 3 | `list_goals`, `set_goal` | Shows goals with progress, or sets the target for a year |

Errors come back as tool text, like the existing tools.

## Part 1: books

New class `McpBookTools` in `adapter/in/mcp`, using `BookRepository` and `BookService`.

**Finding the book (`update_book`)**
- Exactly one of `id`, `isbn` or `title` (+ optional `author`). These only find the book; they are
  never changed, so a title can't be renamed by mistake.
- A title must match in full (ignoring case). Several matches, or only partial ones, change nothing:
  the reply lists the candidates with their ids.

**Changing fields**
- `read_status`, `rating` (0.5-5), `progress` (0-100), `started_at`, `finished_at`, `purchased_at`,
  `review`, `format`, `series`, `series_number`.
- Absent = unchanged, null = cleared (`read_status` can't be cleared). Dates follow a status change
  as in the app, through `BookService.update`.
- An unknown argument is an error, so a misspelled field is never silently ignored.

**`add_book`**
- `title` + `author`, or `isbn`; plus the fields above. `read_status` defaults to `WANT_TO_READ`.
- A book with the same ISBN, or the same title and author, is reported instead of added again.
  `allow_duplicate: true` adds it anyway (owning several copies is allowed).
- Hyphens and spaces in an ISBN are removed. Details and cover are fetched in the background.

`check_book` and `get_book_by_isbn` also show the id, format, series, dates and review of a single
book.

## Part 1: steps

1. Failing tests in `McpTest` for every rule above.
2. `McpBookTools`, wired through `McpController` and `App`.
3. Update README, `.claude/rules/mcp.md` and the test counts.
4. Full test suite, then a try-out against a throwaway database, never the real books.

## Part 2: shelves

`ShelfService` takes over the shelf rules from `ShelfController`; REST answers stay the same. New
class `McpShelfTools`.

- A shelf is given as `shelf`: its id or full name (ignoring case). An unknown name changes nothing
  and the reply lists the shelves.
- `save_shelf` without `shelf` creates; with `shelf` it changes only the given fields. A misspelled
  shelf name can therefore never create a new shelf by mistake.
- `add_to_shelf` and `remove_from_shelf` take one book, found as in `update_book`. Removing only
  considers books on that shelf.
- Sort order, reordering and deleting shelves stay in the app.

## Part 3: reading goals

`GoalService` takes over the goal rules and the progress calculation from `GoalController`; REST
answers stay the same. New class `McpGoalTools`.

- `list_goals` shows every goal with books finished, percentage and pace.
- `set_goal` takes `target` and an optional `year` (default this year). It creates the goal, or
  replaces the target and says what it was before.
- Deleting a goal stays in the app.
