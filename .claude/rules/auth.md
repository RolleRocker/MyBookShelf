---
paths:
  - "src/main/java/com/bookshelf/adapter/out/auth/**"
  - "src/main/java/com/bookshelf/adapter/in/http/**"
  - "src/main/java/com/bookshelf/framework/http/**"
  - "src/main/java/com/bookshelf/App.java"
  - "src/test/java/com/bookshelf/*Auth*"
  - "src/test/java/com/bookshelf/LoginSecurityTest.java"
---

# Authentication & Google OAuth

- **Authentication** — hand-built JWT (HMAC-SHA256) with required `iss`/`aud` claims and `alg` header validation (prevents `alg:none` bypass). PBKDF2 passwords (310k iterations, 16-byte salt). Constant-time comparison via `MessageDigest.isEqual()` for both signatures and password hashes. JWT payload built via Gson to prevent JSON injection. Deny by default: public routes are only `GET /health`, `GET /auth/config`, static assets (`/` or a path whose last segment has a file extension, outside the API prefixes — `AuthMiddleware.isStaticAssetPath`), `GET /books/{uuid}/cover` (`<img>` can't send a token), `POST /auth/{register,login,google}`. A new GET route is protected unless added to `createAuthMiddleware`. Login always runs PBKDF2 (dummy salt for unknown users and Google-only accounts) so timing doesn't reveal usernames, and Google-only accounts get 401, not 500. `POST /auth/{login,register,google}` is rate-limited to 10/min per client IP (`App.createAuthRateLimiter`, TCP peer address — `X-Forwarded-For` is ignored). **Browser sessions use an HttpOnly cookie** (`SessionCookie`: `bookshelf_session`, `SameSite=Strict`, `Path=/`, 24 h, `Secure` when `X-Forwarded-Proto: https`) set by login/register/google and cleared by `POST /auth/logout`; the frontend never sees the token (localStorage only holds `username` as a UI hint) — enforced by `FrontendAuthTest`. The token is still returned in the JSON body for API clients, which send `Authorization: Bearer` (takes precedence over the cookie). CSRF: `AuthMiddleware.isCrossSiteWrite` rejects (403) any non-GET whose `Origin` doesn't match `Host`/`X-Forwarded-Host`, and cookie-authenticated non-GETs without a same-host `Origin` or `Referer`. Everything else (incl. `POST /mcp`) needs a JWT; `POST /mcp` also accepts `MCP_API_KEY` (exact path only). Route config lives in `App.createAuthMiddleware` — tests use it too. Tokens expire after 24h. Password: 8-128 chars
- **Google OAuth** — GIS credential flow. Backend verifies RS256 ID tokens using Google JWKS public keys (cached, volatile immutable Map for atomic refresh). Google-only users have null password/salt. The email is only trusted (stored, used for the username) when `email_verified` is true. Sign-up retries on a username collision and logs in if a concurrent request already created the same Google account (unique `google_id` index)
