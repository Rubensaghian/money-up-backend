# Deployment

## 1. Database (Supabase SQL editor)

Run every file in `db/migrations` in numeric order: `001_spring_session.sql`, then
`002_notifications.sql`. Both use `if not exists`, so re-running is safe. Do this **before** the
app starts; `ddl-auto=validate` fails startup if columns are missing, and sessions need the
`app.spring_session*` tables. The Supabase editor runs a script as one transaction, so one failing
statement rolls back the whole file (run the first statement alone to find it).

`001` ships on branch `feature/durable-sessions`.

## 2. Environment variables (names only)

| Variable | Notes |
|---|---|
| `SPRING_PROFILES_ACTIVE=prod` | secure cookie, proxy headers, hidden errors |
| `SUPABASE_URL` | JDBC URL |
| `PLAID_CLIENT_ID`, `PLAID_SECRET` | |
| `PLAID_ENV` | defaults to `SANDBOX`; set `PRODUCTION` for real banks |
| `PLAID_WEBHOOK` | public HTTPS URL of `/api/plaid/webhook` |
| `TOKEN_ENCRYPTION_SECRET`, `TOKEN_ENCRYPTION_SALT` | **back up**; losing them makes every stored Plaid token unreadable |
| `NOTIFICATION_EMAIL`, `NOTIFICATION_PASS` | Gmail address and an app password (needs 2FA) |
| `SESSION_COOKIE_SECURE` | sessions branch; the prod profile already forces `true` |
| `CORS_ALLOWED_ORIGIN` | only if frontend and API are on different origins (they should not be) |
| `RUN_DB_TESTS` | optional, runs the DB smoke test; leave unset in CI |

Locally these come from `backend/.env` (untracked, via `spring.config.import`).

## 3. Hosting plan: PLANNED, NOT YET IMPLEMENTED

There is no `Dockerfile`, `render.yaml` or static-serving config in the repo yet.

**One Render web service, one domain.** The React app is built (`npm run build` in `MoneyUp`, output
`dist/`) and copied into the jar under `src/main/resources/static/`. Spring Boot serves it, and
the API runs on the same host.

Needed (none done):
- `Dockerfile`: build frontend, build backend (`./gradlew bootJar`) with `dist/` in static resources. The build uses Java 26; **availability of a Java 26 base image is unverified**.
- SPA fallback: unknown non-API paths (e.g. `/budgets`) must return `index.html`, otherwise a refresh 404s.
- Security rules: permit the static files and `/` without login.
- The Plaid link calls are **not** under `/api`: `POST /generate_link_token`, `POST /swap_public_token`. Keep them routed to Spring (they are in dev via the Vite proxy).
- `render.yaml` with the env var names above (no values).

Why same-domain:
- Cookie auth: no CORS, no cross-site cookie settings (CORS currently allows no credentials).
- The rate limiter keys on client IP. A proxy in front (e.g. Vercel rewrites) makes everyone share the proxy IP, so 10 logins/min would lock out all users.

Why not Vercel + Render: it needs rewrites or CORS plus credentials, adds a proxy hop and the IP problem above. Moving the frontend to a CDN later is a few hours of work.

Render notes (not re-verified): the free tier sleeps when idle, so Plaid webhooks are missed and
the first request is slow. Use a paid instance (about $7/month when last checked). Keep Supabase as the DB.

## 4. Rollout

1. Deploy with `PLAID_ENV=SANDBOX` first and run the checklist below.
2. Confirm Plaid production access is approved and the domain/webhook URL is registered.
3. Switch `PLAID_ENV=PRODUCTION`. Existing sandbox links will not work; relink.

## 5. First-run checklist

- [ ] App starts (schema validates)
- [ ] Sign up, log in, restart the service, still logged in
- [ ] Wrong password 11 times in a minute returns 429
- [ ] Link a bank, transactions appear
- [ ] Plaid webhook arrives (watch logs for verification failures)
- [ ] Set a low budget and threshold, add a transaction, receive the alert email (check spam)
- [ ] Settings page saves frequency and threshold
- [ ] Errors do not show stack traces

## 6. Rollback

- App: redeploy the previous image/commit. The new columns and tables are additive and safe to leave.
- Sessions: removing the sessions branch config falls back to in-memory sessions; users log in again.
- Do not change `TOKEN_ENCRYPTION_*` when rolling back.
