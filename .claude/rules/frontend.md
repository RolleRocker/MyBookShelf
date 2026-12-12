---
paths:
  - "static/**"
---

# Frontend (static/)

- CSP (`ResponseWriter.CONTENT_SECURITY_POLICY`) forbids inline scripts and inline `on*=` handlers — put JS in `static/*.js` and use `addEventListener`; `ContentSecurityPolicyTest` scans these files for violations.
- Filter/sort/group handlers call `refreshCurrentView()` (shelf-aware), never `renderFilteredBooks()` directly.
- Deleting is deferred with an Undo toast (`pendingDeletes`, flushed with `keepalive` on `pagehide`).
- `style.css` has a global `[hidden] { display: none !important }` — show/hide elements with `el.hidden`, never by `style.display` on a hidden-by-default element.
- The frontend never sees the session token (HttpOnly cookie; localStorage only holds `username`) — enforced by `FrontendAuthTest`.
