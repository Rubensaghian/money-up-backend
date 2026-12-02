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
| `SENTRY_DSN` | error monitoring (section 7); blank = off |
| `RUN_DB_TESTS` | optional, runs the DB smoke test; leave unset in CI |

Locally these come from `backend/.env` (untracked, via `spring.config.import`).

## 3. Hosting: one Render web service (implemented)

**One Render web service, one domain.** The `Dockerfile` (repo root) is a three-stage build:
1. Node stage: `git clone` the frontend repo, `npm ci && npm run build`.
2. JDK 26 stage (`eclipse-temurin:26-jdk`, tag verified to exist): copies the frontend `dist/` into `src/main/resources/static/` and runs `./gradlew bootJar`.
3. `eclipse-temurin:26-jre` runtime; listens on Render's `PORT`.

The frontend is a separate repo, so the build clones it. Build args: `FRONTEND_REPO` (default `https://github.com/Rubensaghian/MoneyUp.git`) and `FRONTEND_REF` (branch or tag, default `main`). The repo must be public, or the URL needs a token. In Render, set them under the service's Docker build args if you need a different ref. Local check: `docker build -t moneyup .`.

- SPA fallback: `SpaRoutes` forwards the client routes (`/login`, `/signup`, `/accounts`, `/budget`, `/cashflow`, `/settings`, `/transactions`) to `index.html`. The list is explicit so `/api`, `/generate_link_token`, `/swap_public_token` and `/assets` are never hijacked. **Adding a route to `App.tsx` means adding it to `SpaRoutes`.**
- Security: `SecurityConfig` permits GET on those routes, `/index.html`, `/favicon.ico`, `/assets/**` and root-level `.svg`/`.png`. Everything else, including `/api/**`, is unchanged. `StaticAndSpaAccessTests` covers both.
- The Plaid link calls are **not** under `/api` (`POST /generate_link_token`, `POST /swap_public_token`); Spring serves them directly, same host.
- `render.yaml` is the Blueprint: env var names only, secrets are `sync:false`. It has no `healthCheckPath` because there is no public health endpoint.

Why same-domain:
- Cookie auth: no CORS, no cross-site cookie settings (CORS currently allows no credentials).
- The rate limiter keys on client IP. A proxy in front (e.g. Vercel rewrites) makes everyone share the proxy IP, so 10 logins/min would lock out all users.

Why not Vercel + Render: it needs rewrites or CORS plus credentials, adds a proxy hop and the IP problem above. Moving the frontend to a CDN later is a few hours of work.

Render notes (not re-verified): the free tier sleeps when idle, so Plaid webhooks are missed and
the first request is slow. `render.yaml` uses a paid plan (`starter`, about $7/month when last checked). Keep Supabase as the DB.

Remaining manual steps:
1. Run the DB migrations in Supabase (section 1).
2. Create the Render account, connect the backend repo, create the Blueprint from `render.yaml`, and fill the `sync:false` env vars.
3. Plaid dashboard: register the service URL and set `PLAID_WEBHOOK` to `https://<domain>/api/plaid/webhook` (and the allowed redirect/domain for production).
4. Optional custom domain in Render (DNS CNAME); update `PLAID_WEBHOOK` to match.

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

## 7. Runbook: errors, backups, restore

### Error monitoring (Sentry)

Off unless `SENTRY_DSN` is set. When set, every `ERROR` log is sent to Sentry: unhandled
500s, Plaid 502s, webhook 502/503s and background job failures. New code gets the same by
using `log.error("constant text {}", value, exception)`.

**Sent:** exception class names, stack frames, logger name, level, time, and for `com.moneyup`
loggers the unfilled message template. **Not sent:** exception messages, log arguments, request
bodies, cookies, headers, usernames or tokens (`ErrorMonitoringConfig`, with a test). So never
build a log message by string concatenation. For the details of an error, find the same time in
the Render logs.

Setup (once):
1. Create a Sentry account and a Java project, and copy its DSN.
2. Render > service > Environment: set `SENTRY_DSN`, then redeploy.
3. Sentry > Alerts: email on every new issue, and on a spike in event count.
4. Sentry > project Security & Privacy: keep data scrubbing on and turn on "Prevent Storing of IP Addresses".
5. Render > notifications: turn on failure emails. Startup failures happen before Sentry starts.

Not covered: the service being down or hanging (nothing is logged), and 500s that Spring only
logs as a warning (for example a response that cannot be serialized).

### When something breaks

1. Sentry issue (or user report): note the logger, exception type and time.
2. Render > Logs at that time for the full message. Render > Events for a recent deploy.
3. Started with a deploy: roll back (section 6).
4. `Plaid ...`, `Sync ...` or webhook errors: check Plaid's status page and dashboard logs.
5. Database errors: check Supabase status, project not paused, connection limit and disk usage.
6. `Password reset email failed` or `Notification channel ...`: check the Gmail app password.

### Database backups

Check these in the Supabase dashboard before real users sign up. None of it can be checked from this repo.

- [ ] Plan is Pro or higher. **Free projects get no daily backups.**
- [ ] Database > Backups lists a backup from the last 24 hours.
- [ ] Decide on Point-in-Time Recovery (paid add-on). Without it, a restore can lose up to a day of data. With it, worst case is about 2 minutes, and it replaces daily backups.
- [ ] `TOKEN_ENCRYPTION_SECRET` and `TOKEN_ENCRYPTION_SALT` are saved in a password manager. They are not in any database backup.

Daily backup retention: Pro 7 days, Team 14, Enterprise up to 30. Deleting the project also
deletes its backups, so keep an occasional off-site dump (required on the Free plan). It needs
the Supabase CLI and Docker:

Write dumps **outside the repository**, and run the restore commands from the same folder.

```bash
mkdir -p -m 700 ~/moneyup-backups && cd ~/moneyup-backups
supabase db dump --remote="$DB_URL" -f roles.sql --role-only
supabase db dump --remote="$DB_URL" -f schema.sql
supabase db dump --remote="$DB_URL" -f data.sql --use-copy --data-only -x "storage.buckets_vectors" -x "storage.vector_indexes"
```

`DB_URL` is the Postgres connection string from the dashboard's Connect button (not the JDBC
`SUPABASE_URL`). The files hold users' bank data: encrypt them and never commit them. Check that
`schema.sql` and `data.sql` contain the `app` schema.

### Restore

Stop the Render service first (Suspend), so nothing writes during the restore.

- **From a Supabase backup:** Database > Backups, pick the last one before the incident, confirm.
  The project is unavailable while it restores, and everything written after that point is lost.
  To keep the current data, restore to a new project instead and point `SUPABASE_URL` at it.
- **From a dump, into a new empty project:**

  ```bash
  psql --single-transaction --variable ON_ERROR_STOP=1 \
    --file roles.sql --file schema.sql \
    --command 'SET session_replication_role = replica' \
    --file data.sql --dbname "$NEW_DB_URL"
  ```

  Then point `SUPABASE_URL` at the new project.

Daily backups do not keep custom role passwords: reset them if the app connects with a custom role.

After either restore:
1. In the SQL editor run `delete from app.spring_session;` (everyone logs in again; no revived sessions).
2. Resume the service with the same `TOKEN_ENCRYPTION_*` values.
3. Catch up bank data in the Render shell (flags as in [architecture.md](architecture.md#manual-sync-operator-only);
   pool of 2 because the Supabase session pooler allows only 15 clients):
   `SPRING_DATASOURCE_HIKARI_MAXIMUM_POOL_SIZE=2 java -jar /app.jar --moneyup.sync-all=true --spring.main.web-application-type=none`
4. Run the first-run checklist (section 5). Tell users that changes after the restore point
   (signups, password changes, budgets, deletions) must be redone, and delete again any account
   that was deleted after that point.

**MFA** (added on a separate branch): a restore also brings back MFA recovery codes that were
already used, and reverts MFA being turned on or off after the restore point. Ask affected users to
generate new recovery codes and to check their MFA setting.

Practise a restore into a throwaway project once before launch.

Sources: [Supabase backups](https://supabase.com/docs/guides/platform/backups),
[backup and restore with the CLI](https://supabase.com/docs/guides/platform/migrating-within-supabase/backup-restore).
