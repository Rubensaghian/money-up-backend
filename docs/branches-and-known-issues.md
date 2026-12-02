# Branches and known issues

None of these are pushed or merged. Merge them yourself, in this order.

## Backend (`money-up-backend`)

| # | Branch | Based on | Contains |
|---|---|---|---|
| 1 | `feature/durable-sessions` | `main` | Spring Session JDBC, 7-day cookie, `001_spring_session.sql` |
| 2 | `feature/budget-notifications` | `main` | notification service, alert rules, settings endpoint, mail starter and SMTP settings, `002_notifications.sql` |
| 3 | `fix/deploy-blockers` | 2 | prod profile, env CORS origin, auth rate limiting, password limits |
| 4 | `fix/should-fix` | 3 | alert row lock, after-commit send, `ONCE` semantics, `PLAID_ENV`, webhook key cache, opt-in DB test |
| 5 | `docs/architecture-and-deploy` | 4 | these docs |

1 and 2 can merge in either order. 3 to 5 are stacked, so merge each after the one before.

## Frontend (`MoneyUp`)

| # | Branch | Contains |
|---|---|---|
| 1 | `feature/budget-notifications` | Settings page and `/settings` route |
| 2 | `fix/deploy-blockers` | sign-up password rules (8 to 72 bytes) |
| 3 | `fix/should-fix` | `ONCE` label matches backend |

Stacked in that order.

## Known gaps and unverified

- Row lock and budget-alert after-commit sending are covered only by mocked unit tests. No test runs overlapping syncs.
- Database tests use a throwaway Postgres only. Nothing has been run against the real database, SMTP server, Plaid webhook or proxy.
- Gmail: the ~500/day limit was not verified, and mail from a personal Gmail may land in spam once there are many users. Switching to Brevo or similar is an SMTP property change.
- Rate limiter and the webhook key cache are in memory, per instance. More than one instance means separate counters.
- Alerts are not retried if the email fails (logged only), and alert state is saved before sending.
- The first Plaid link syncs historical transactions, which can trigger an alert per budget.
- `DAILY_DIGEST` is a cap, not a summary.
- Losing `TOKEN_ENCRYPTION_SECRET` or `_SALT` makes all stored Plaid tokens unreadable.
- Logout deletes the `JSESSIONID` cookie, but Spring Session's default cookie is `SESSION`. Cosmetic; the server session is still invalidated.
- Tests: `contextLoads` is skipped unless `RUN_DB_TESTS` is set.
- Hosting files (Dockerfile, SPA fallback, `render.yaml`) do not exist yet; see `deployment.md`.

## Scalability

Sessions are in Postgres and the alert lock is a database row lock, so multiple instances work for
those. First limits to hit: the in-memory rate limiter, Supabase connection pool size, Plaid sync and
email sending inside webhook handling (move to a queue at larger scale), and Gmail's sending limit.
Serving the frontend from the jar is fine at this size; a CDN can come later.
