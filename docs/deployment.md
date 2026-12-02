# Deployment

## 0. Local development (no real credentials)

Needs Docker. From the repo root:

```bash
docker compose up -d --wait                  # Postgres on localhost:55433
SPRING_PROFILES_ACTIVE=dev ./gradlew bootRun # Flyway builds the schema, app on :8080
docker compose down                          # add -v to delete the data
RUN_DB_TESTS=1 ./gradlew test                # optional smoke test, needs the database up
```

The `dev` profile:

- **Never reads `.env`.** Set the profile in the shell or IDE run configuration, as above; a line in `.env` does not do it.
- Refuses to start if an environment variable or argument points it at a non-local database or non-sandbox Plaid.
- Logs emails (including password-reset links) instead of sending them.

Compose does not load `db/schemas`: those files are reference only and Flyway owns the schema.
Do not point `migrationTest` at this database, because it drops schema `app`.

**Plaid:** sign-up, log-in, budgets and settings work with no account. Linking a bank and syncing need
sandbox keys, passed as environment variables:

```bash
PLAID_CLIENT_ID=<id> PLAID_SECRET=<sandbox secret> SPRING_PROFILES_ACTIVE=dev ./gradlew bootRun
```

Webhooks also need a public tunnel to `/api/plaid/webhook`, passed as `PLAID_WEBHOOK`.

## 1. Database migrations (Flyway)

With the `prod` or `dev` profile, the app runs `src/main/resources/db/migration` at startup, before Hibernate
validates the schema.
Applied versions are recorded in `app.flyway_schema_history`. Nothing is run by hand any more.

| Database | What happens on startup |
|---|---|
| Empty | `V0` (base schema) to the latest run |
| Set up by hand, no history table | baselined at 0 (`V0` skipped), then `V1` onward all run. They are safe over already-applied changes, so it does not matter which old scripts were run |
| Already managed by Flyway | only new versions run |

**Flyway is off unless the profile is `prod` (`render.yaml` sets it) or `dev` (local database only,
section 0).** A run with `.env` and no profile does not migrate that database; if its schema is behind,
startup fails validation instead. With `prod`, starting the app migrates whatever `SUPABASE_URL` points
to. A misnamed migration file fails startup.

### First production rollout (once)

1. Back up the database (Supabase dashboard, or `pg_dump --schema=app`).
2. Check that the user in `SUPABASE_URL` may create tables in `app` and owns the existing ones
   (every row below should show that user), or the migrations fail:
   `select tablename, tableowner, current_user from pg_tables where schemaname = 'app';`
3. Use a direct or session-mode connection (port 5432), not the transaction pooler (6543).
4. Check that the service has `SPRING_PROFILES_ACTIVE=prod`, then deploy. The log should show a baseline at version 0 and then versions 1 to 5.
5. Confirm: `select version, success from app.flyway_schema_history order by installed_rank;`

`V3` gives a default budget only to users who do not have one.

### Writing a migration

- Add `V<next>__short_name.sql` next to the others and name tables `app.<table>`.
- Never edit or rename a migration that has been applied anywhere: startup fails on the checksum.
- If two branches take the same number, renumber the one that merges second.
- Keep changes additive so the previous app version still works. Drop columns in a later release.
- Update `db/schemas` (reference only, never executed) and the entities.
- Test with Docker running: `./gradlew dbTest` (CI runs the same task). It starts a throwaway Postgres
  with Testcontainers, runs the migration and repository tests, and removes the container.

### Rolling back

- A migration that fails is rolled back by Postgres and the app does not start. Fix the file and redeploy.
- An applied migration has no automatic undo. Write a new, higher version that reverses it.
  Do not delete rows from the history table or remove the file.
- Rolling back only the app is fine while the schema changes are additive.
- Lost data comes back only from a backup.

## 2. Environment variables (names only)

| Variable | Notes |
|---|---|
| `SPRING_PROFILES_ACTIVE=prod` | secure cookie, proxy headers, hidden errors |
| `SUPABASE_URL` | JDBC URL |
| `PLAID_CLIENT_ID`, `PLAID_SECRET` | |
| `PLAID_ENV` | defaults to `SANDBOX`; set `PRODUCTION` for real banks |
| `PLAID_WEBHOOK` | public HTTPS URL of `/api/plaid/webhook` |
| `TOKEN_ENCRYPTION_SECRET`, `TOKEN_ENCRYPTION_SALT` | **back up**; losing them makes every stored Plaid token and TOTP secret unreadable (MFA users cannot log in with their app) |
| `NOTIFICATION_EMAIL`, `NOTIFICATION_PASS` | Gmail address and an app password (needs 2FA) |
| `SESSION_COOKIE_SECURE` | sessions branch; the prod profile already forces `true` |
| `CORS_ALLOWED_ORIGIN` | only if frontend and API are on different origins (they should not be) |
| `RUN_DB_TESTS` | optional, runs the DB smoke test against the local dev database (section 0); leave unset in CI |

Without the `dev` profile, a local run takes these from `backend/.env` (untracked, via `spring.config.import`).
`.env.example` lists them with safe local values.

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
1. Back up and check the database before the first deploy (section 1).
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
- [ ] Turn on two-step verification on Profile with a real authenticator app, log out, log in with a code
- [ ] "Connect bank" is refused before two-step verification is on
- [ ] Then submit the MFA attestation in the Plaid dashboard (due 2027-06-02)
- [ ] Link a bank, transactions appear
- [ ] Plaid webhook arrives (watch logs for verification failures)
- [ ] Set a low budget and threshold, add a transaction, receive the alert email (check spam)
- [ ] Settings page saves frequency and threshold
- [ ] Errors do not show stack traces

## Lost authenticator

A user logs in with a recovery code, then turns two-step verification off and on again. Password reset does
**not** remove it. With no recovery codes left, an operator must first verify who is asking, then run:

```sql
delete from app.mfa_recovery_code where user_id = (select id from app."user" where username = '<name>');
delete from app.user_mfa where user_id = (select id from app."user" where username = '<name>');
```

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
- Rolling back to an image without MFA silently makes every login password-only again.
