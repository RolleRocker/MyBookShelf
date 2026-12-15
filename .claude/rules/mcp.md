---
paths:
  - "src/main/java/com/bookshelf/adapter/in/mcp/**"
  - "src/test/java/com/bookshelf/McpTest.java"
  - ".mcp.json"
---

# MCP Integration

`POST /mcp` — Streamable HTTP transport (stateless), JSON-RPC 2.0. Requires `Authorization: Bearer <JWT or MCP_API_KEY>`; `.mcp.json` sends `${MCP_API_KEY}` from Claude Code's environment. Tools: `check_book`, `search_books`, `list_books` (filters: `readStatus`, `genre`, `format`, `series`), `get_book_by_isbn`, `get_bookshelf_stats`, `list_series` (`active_only?`, default all), `update_series` (`name` + optional `latest_released`, `upcoming`, `checked_at`, `notes`; absent = unchanged, null clears; errors returned as tool text). Configured via `.mcp.json`. Server must be running.
