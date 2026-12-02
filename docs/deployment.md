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
| `SENTRY_DSN` | error monitoring (section 7); blank = off |
| `RUN_DB_TESTS` | optional, runs the DB smoke test; leave unset in CI |

Without the `dev` profile, a local run takes these from `backend/.env` (untracked, via `spring.config.import`).
`.env.example` lists them with safe local values.

## 3. Hosting: one Render web service (implemented)

**One Render web service, one domain.** The `Dockerfile` (repo root) is a three-stage build:
1. Node stage: fetch the pinned frontend commit, `npm ci && npm run build`.
2. JDK 26 stage (`eclipse-temurin:26-jdk`, tag verified to exist): copies the frontend `dist/` into `src/main/resources/static/` and runs `./gradlew bootJar`.
3. `eclipse-temurin:26-jre` runtime; listens on Render's `PORT`.

The frontend is a separate repo, so the build fetches it. Build args: `FRONTEND_REPO` (default `https://github.com/Rubensaghian/MoneyUp.git`) and `FRONTEND_REF` (pinned to a full commit SHA in the `Dockerfile`). The repo must be public, or the URL needs a token. Local check: `docker build -t moneyup .`; to try another frontend version locally, add `--build-arg FRONTEND_REF=<full SHA, branch or tag>`.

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
   `SPRING_DATASOURCE_HIKARI_MAXIMUM_POOL_SIZE=2 java -jar /app.jar --moneyup.sync-all=true --server.port=0`
4. Run the first-run checklist (section 5). Tell users that changes after the restore point
   (signups, password changes, budgets, deletions) must be redone, and delete again any account
   that was deleted after that point.

**MFA** (added on a separate branch): a restore also brings back MFA recovery codes that were
already used, and reverts MFA being turned on or off after the restore point. Ask affected users to
generate new recovery codes and to check their MFA setting.

Practise a restore into a throwaway project once before launch.

Sources: [Supabase backups](https://supabase.com/docs/guides/platform/backups),
[backup and restore with the CLI](https://supabase.com/docs/guides/platform/migrating-within-supabase/backup-restore).
- Rolling back to an image without MFA silently makes every login password-only again.
