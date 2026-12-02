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

## 3. Hosting: one Render web service (implemented)

**One Render web service, one domain.** The `Dockerfile` (repo root) is a three-stage build:
1. Node stage: `git clone` the frontend repo, `npm ci && npm run build`.
2. JDK 26 stage (`eclipse-temurin:26-jdk`, tag verified to exist): copies the frontend `dist/` into `src/main/resources/static/` and runs `./gradlew bootJar`.
3. `eclipse-temurin:26-jre` runtime; listens on Render's `PORT`.

The frontend is a separate repo, so the build clones it. Build args: `FRONTEND_REPO` (default `https://github.com/Rubensaghian/MoneyUp.git`) and `FRONTEND_REF` (branch or tag, default `main`). The repo must be public, or the URL needs a token. In Render, set them under the service's Docker build args if you need a different ref. Local check: `docker build -t moneyup .`.

- SPA fallback: `SpaRoutes` forwards the client routes (`/login`, `/signup`, `/accounts`, `/budget`, `/cashflow`, `/settings`, `/transactions`) to `index.html`. The list is explicit so `/api`, `/generate_link_token`, `/swap_public_token` and `/assets` are never hijacked. **Adding a route to `App.tsx` means adding it to `SpaRoutes`.**
- Security: `SecurityConfig` permits GET on those routes, `/index.html`, `/favicon.ico`, `/assets/**` and root-level `.svg`/`.png`. Everything else, including `/api/**`, is unchanged. `StaticAndSpaAccessTests` covers both.
- The Plaid link calls are **not** under `/api` (`POST /generate_link_token`, `POST /swap_public_token`); Spring serves them directly, same host.
- `render.yaml` is the Blueprint: env var names only, secrets are `sync:false`. Its `healthCheckPath` is `/actuator/health`: public, GET only, answers `{"status":"UP"}` (200) or `{"status":"DOWN"}` (503) and checks only the database, not SMTP or Plaid. A database outage therefore fails the check: Render stops routing to the instance and then restarts it. **Warning:** startup also needs the database, so a restart cannot succeed during the outage and can turn into a restart/crash loop until the database is back.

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

1. In the Render Dashboard, open the service's **Deploys** page, click **Rollback** on the last good deploy and confirm. This reuses that deploy's build artifact, environment variables and health check path. Only deploys whose artifact Render still keeps can be chosen.
2. A dashboard rollback turns **auto-deploy off**. After merging the fix (or a `git revert`), turn it back on under **Settings**, choosing **After CI Checks Pass** (not On Commit).
3. Check that `GET /actuator/health` returns `{"status":"UP"}`, then log in and load transactions.

If the artifact is gone, revert the bad commit on `main` and deploy that. This rebuilds the image with the frontend commit pinned by `FRONTEND_REF` in the `Dockerfile` you are deploying. If the bad change was a frontend bump, reverting it restores the previous pin.

Migration compatibility: rolling back the app does **not** undo database changes.

- Added tables and nullable or defaulted columns are safe to leave. Dropped, renamed or retyped columns can fail startup (`ddl-auto=validate`) or queries, and a new `NOT NULL` column without a default breaks old inserts. Remove or rename only in a later release, once no rollback target uses the old shape.
- With Flyway migrations, rolling back the app leaves newer migrations applied: check that it starts against that schema, and fix schema problems with a new forward migration rather than editing applied ones.

Also:

- Sessions are stored in the database (`app.spring_session*`); leave those tables in place.
- Do not change `TOKEN_ENCRYPTION_*` when rolling back.
