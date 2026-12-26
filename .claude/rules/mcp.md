---
paths:
  - "src/main/java/com/bookshelf/adapter/in/mcp/**"
  - "src/test/java/com/bookshelf/McpTest.java"
  - ".mcp.json"
---

# MCP Integration

`POST /mcp` — Streamable HTTP transport (stateless), JSON-RPC 2.0. Requires `Authorization: Bearer <JWT or MCP_API_KEY>`; `.mcp.json` sends `${MCP_API_KEY}` from Claude Code's environment. Tools: `check_book`, `search_books`, `list_books` (filters: `readStatus`, `genre`, `format`, `series`), `get_book_by_isbn`, `get_bookshelf_stats`, `add_book` and `update_book` (`McpBookTools`, rules in `BookService`; `update_book` finds the book by exactly one of `id`/`isbn`/full `title` + optional `author`, and changes nothing unless exactly one book matches; unknown arguments are errors; `add_book` reports duplicates unless `allow_duplicate`). Books can't be deleted through MCP, by design, `list_series` (`active_only?`, default all), `update_series` (`name` + optional `latest_released`, `upcoming`, `checked_at`, `notes`; absent = unchanged, null clears; errors returned as tool text), `list_purchase_suggestions` (`status?` out|upcoming, `series?`; unowned known series books grouped by series), `list_series_books` (`series`; marks `[owned]`), `upsert_series_book` (`series`, `number` + optional `title`, `release_date`, `release_note`, `url`, `cover_url`; absent = unchanged, null clears), `delete_series_book` (`series`, `number`); errors and not-found come back as tool text. Configured via `.mcp.json`. Server must be running.
