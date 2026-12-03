# Architecture

Spring Boot 4.1 backend (`com.moneyup.backend`), Postgres on Supabase (schema `app`,
`ddl-auto=validate`; in the `prod` and `dev` profiles Flyway migrates it at startup from `src/main/resources/db/migration`).

## Auth and sessions

Server-side session in an HttpOnly cookie. No JWT, no token in browser storage.

| Piece | Where |
|---|---|
| Login / signup / CSRF token / logout | `AuthController` (`/api/auth/login`, `/signup`, `/csrf`), logout at `/api/auth/logout` in `SecurityConfig` |
| Current user | `GET /api/me` (`SessionController`), 401 when no session |
| Session store | Spring Session JDBC, table `app.spring_session` (`db/migration/V1__spring_session.sql`) |
| Session principal | The user id, so a rename keeps every device signed in; look users up with `UserRepository.findByPrincipal`. `/api/me` and login still answer with the username |
| Email | Stored lower case, unique on `lower(email)` (`V8`) |
| Session fixation | `ChangeSessionIdAuthenticationStrategy` on login and signup |
| Two-step login (email code) | Login emails a 6-digit code, answers 202 `{"mfaRequired":true}` and holds only a 10-minute pending marker in the server session (no `SecurityContext`); `POST /api/auth/login/mfa` signs in. Manage at `/api/profile/mfa` (`MfaController`, `MfaService`). While it is on, the email changes only through `/api/profile/email/start` (password; code to the new address) then `/confirm`, which notifies the old address |
| Bank linking | `/generate_link_token` and `/swap_public_token` answer 428 unless the user has MFA on |
| Password reset / account deletion | Reset leaves MFA on and voids pending logins. Turning MFA off and deleting the account need the password (the session already passed MFA); deletion cascades |
| CSRF | `HttpSessionCsrfTokenRepository`; the frontend fetches `/api/auth/csrf` before each mutation. Only `POST /api/plaid/webhook` is exempt |

**Branch note:** Spring Session JDBC and the properties below exist only once
`feature/durable-sessions` is merged. Without them you get Tomcat's in-memory session
(30 min idle, lost on restart).

```
spring.session.jdbc.initialize-schema=never
spring.session.jdbc.table-name=app.SPRING_SESSION
server.servlet.session.timeout=7d
server.servlet.session.cookie.max-age=7d
server.servlet.session.cookie.http-only=true
server.servlet.session.cookie.same-site=lax
server.servlet.session.cookie.secure=${SESSION_COOKIE_SECURE:false}   # prod profile forces true
```

Why this and not the alternatives:
- **JWT:** needs refresh and revocation logic, more code, weaker fit for bank data.
- **Browser storage (localStorage):** readable by any XSS bug. Worst option for bank data.
- **Server session:** revocable (delete the row), HttpOnly, CSRF already built.

The 7 days is an *idle* timeout: every request extends it. For bank data consider 1-2 days
(`server.servlet.session.timeout` and `cookie.max-age`).
`AbsoluteSessionTimeoutFilter` also caps a session's total age at `moneyup.session.absolute-timeout` (default 30d)
no matter how active it is; protected routes then answer 401.

## Notifications

Abstract (not budget-only). Email is the only channel today (Gmail SMTP, free).

```
TransactionSyncService.syncTransactions
  -> saveTransaction (commits)
  -> BudgetAlertService.onTransactionsSaved(newly ADDED transactions only)   [try/catch, never breaks sync]
       -> locks each affected budget row, computes spend (BudgetService.spend), applies rules
       -> publishes NotificationService.Alert event
  -> after the transaction commits: NotificationService -> every NotificationChannel
       -> EmailNotificationChannel -> EmailNotificationSender (SMTP)
```

- **Row lock:** `em.refresh(budget, PESSIMISTIC_WRITE)` serializes overlapping syncs so the same alert is not sent twice.
- **After commit:** `@TransactionalEventListener(AFTER_COMMIT)`, so a failed commit sends nothing. Channel errors are caught and logged (class and message only, never the body).

### Alert rules (per budget, per period)

Period state is on the budget; it resets when the period start changes.

1. Spend reaches the user's threshold (default **90%**, configurable 1-100): send one alert.
2. After that, while spend is over budget, the user's frequency decides:

| `notification_frequency` | Behaviour |
|---|---|
| `EVERY_TRANSACTION` (default) | alert on every new counted transaction while over budget |
| `ONCE` | one threshold alert plus one first-over-budget alert per period |
| `DAILY_DIGEST` | at most one over-budget alert per day (budget clock zone). A cap, **not** a summary email |

A batch that crosses both the threshold and 100% sends one message. Modified transactions never
trigger alerts. Users with `notifications_enabled=false` get nothing.

### Settings

`GET` / `PATCH /api/settings/notifications` (`NotificationSettingsController`). Always acts on the
logged-in user. Body fields (all optional on PATCH): `notificationsEnabled`, `notificationFrequency`
(`EVERY_TRANSACTION|ONCE|DAILY_DIGEST`), `alertThresholdPercent` (1-100). Frontend: `/settings` page.

### Columns (`db/migration/V2__notifications.sql`)

- `app."user"`: `notifications_enabled`, `notification_frequency`, `alert_threshold_percent`
- `app.budget`: `alert_period_start`, `alert_threshold_sent`, `last_over_alert_at`

### Add a channel (Telegram, web push, ...)

1. Create a `@Component` that implements `NotificationChannel` (`void send(UUID userId, String subject, String body)`). The body is HTML; strip or convert it if your channel needs plain text.
2. That is all: `NotificationService` injects `List<NotificationChannel>` and sends through every bean. There is no per-user channel choice yet, so add a user column and a check in your channel if you need one.

## Security measures

| Measure | Where |
|---|---|
| Rate limit, 429: login/signup/password reset at 10/min per IP and per username; `PUT /api/profile/password` and `DELETE /api/profile` (one shared count) at 10/min per IP and per user id | `config/AuthRateLimitFilter` (runs after the security chain; in memory, single instance) |
| MFA code guesses: 5 failed per 15 min per user id, and 10 attempts/min per IP, shared by login, enable and email change | `config/AuthRateLimitFilter` |
| Emailed codes expire after 10 minutes; only their SHA-256 is kept, in the server session | `MfaService` |
| Password 8+ chars and max 72 UTF-8 bytes (BCrypt limit), username 3-20 | `SignupRequest`, `LoginRequest`, frontend `SignUp.tsx` |
| CORS origin from env, default `http://localhost:5173`; no credentials, so cookie auth is same-origin only | `SecurityConfig`, `CORS_ALLOWED_ORIGIN` |
| Prod profile: secure cookie, `forward-headers-strategy=native`, no stack traces/messages in errors | `application-prod.properties` |
| Plaid webhook: ES256 JWT, kid format check, `iat` window (5 min, 30 s skew), body SHA-256 match; keys cached 10 min (unknown kid 1 min, bounded) | `PlaidWebhookVerificationService` |
| Plaid access tokens encrypted at rest (`Encryptors.delux`, secret + salt from env) | `TokenEncryptionConfig` |
| Budget names HTML-escaped in alert email, CR/LF stripped from subject | `BudgetAlertService` |

The rate limiter uses `getRemoteAddr()`, which is the real client IP only when the proxy is trusted
by `server.forward-headers-strategy=native`. Behind a second proxy it would see that proxy's IP.

## Bank connection status and reconnect

`plaid_connection` holds `error_code` (login or account problem, from ITEM webhooks and `/accounts/get`),
`transactions_synced_at` and `transactions_failed_at`. `GET /api/accounts` returns all three. A user fixes a broken
login with Link update mode: `POST /api/connections/{id}/link_token`, then `POST /api/connections/{id}/reconnected`.
No public token is exchanged.

## Stale balance refresh

Accounts and balances refresh after a webhook sync. As a fallback, `PlaidService.refreshStaleAccounts` runs hourly
(first run 5 minutes after startup) and refreshes any connection not fetched in 24 hours. It calls Plaid
`/accounts/get` (Plaid's cached balances) and does not sync transactions.

## Manual sync (operator only)

There is no HTTP endpoint for this. Starting the app with `--moneyup.sync-all=true` runs a one-shot job
(`SyncAllRunner`): for every Plaid connection of every user it updates the item's webhook to `plaid.webhook`
(Plaid `/item/webhook/update`), then runs `TransactionSyncService.syncTransactions`. A failure on one connection is
logged (connection id and Plaid error code/type, never tokens) and does not stop the rest. It logs
`connections / synced / failed` and exits with code 0 if all succeeded, 1 otherwise. Without the flag nothing runs.

Local run (set the same env var names as production: `SPRING_DATASOURCE_URL`, `SPRING_DATASOURCE_USERNAME`,
`SPRING_DATASOURCE_PASSWORD`, the Plaid and token-encryption variables; `PLAID_WEBHOOK` must be the production
webhook URL because it is written to Plaid):

```
SPRING_DATASOURCE_HIKARI_MAXIMUM_POOL_SIZE=2 \
./gradlew bootRun --args='--moneyup.sync-all=true --server.port=0'
```

The job needs web mode (do not set `web-application-type=none`, startup fails); `--server.port=0` picks a free
port so it does not clash with a running service. Keep the pool at 2: the Supabase session pooler allows only 15 clients. The same flags work with
`java -jar app.jar ...`, so it can also run as a Render Cron Job or one-off job using the same Docker image.

A large catch-up sync can send a burst of budget alert emails (at most one per budget per batch).
