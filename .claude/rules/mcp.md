---
paths:
  - "src/main/java/com/bookshelf/adapter/in/mcp/**"
  - "src/test/java/com/bookshelf/McpTest.java"
  - ".mcp.json"
---

# MCP Integration

`POST /mcp` — Streamable HTTP transport (stateless), JSON-RPC 2.0. Requires `Authorization: Bearer <JWT or MCP_API_KEY>`; `.mcp.json` sends `${MCP_API_KEY}` from Claude Code's environment. Tools: `check_book`, `search_books`, `list_books`, `get_book_by_isbn`, `get_bookshelf_stats`. Configured via `.mcp.json`. Server must be running.
