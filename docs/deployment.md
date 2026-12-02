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
1. Node stage: fetch the pinned frontend commit, `npm ci && npm run build`.
2. JDK 26 stage (`eclipse-temurin:26-jdk`, tag verified to exist): copies the frontend `dist/` into `src/main/resources/static/` and runs `./gradlew bootJar`.
3. `eclipse-temurin:26-jre` runtime; listens on Render's `PORT`.

The frontend is a separate repo, so the build fetches it. Build args: `FRONTEND_REPO` (default `https://github.com/Rubensaghian/MoneyUp.git`) and `FRONTEND_REF` (pinned to a full commit SHA in the `Dockerfile`). The repo must be public, or the URL needs a token. Local check: `docker build -t moneyup .`; to try another frontend version locally, add `--build-arg FRONTEND_REF=<full SHA, branch or tag>`.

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

### Releasing

Render deploys backend `main` only after its CI checks pass (`autoDeployTrigger: checksPass` in `render.yaml`). A frontend merge does not change what ships. It also stops triggering deploys once the Render deploy hook job is removed from the frontend repo's CI; until then, a frontend merge still redeploys the backend and skips this gate. To ship a new frontend:

1. Get the commit: `git ls-remote https://github.com/Rubensaghian/MoneyUp.git refs/heads/main`.
2. Confirm the frontend CI passed on that commit.
3. In a backend PR, set `ARG FRONTEND_REF=` in the `Dockerfile` to the full 40-character SHA (short SHAs fail).
4. Merge once CI is green. Render deploys when the checks on `main` pass.

Do not use a Render deploy hook: it deploys without waiting for CI.

**Never set a `FRONTEND_REF` (or `FRONTEND_REPO`) env var in Render.** Render passes env vars to Docker as build args, so it would silently override the pin.

**Tests:** the image build skips them (`-x test`). The gate is CI (the Gradle test tasks and `bootJar` in `.github/workflows/ci.yml`, required on PRs and run again on `main`), so running them in the image would only repeat it. A manual deploy in the Render dashboard skips the gate, so check CI first. CI does not build the Docker image or the frontend, so a bad `FRONTEND_REF` shows up only as a failed Render build.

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
