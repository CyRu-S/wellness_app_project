# Mr_Care backend

The API uses Java 21, Spring Boot, PostgreSQL, Flyway, and JWT authentication. Run these commands from `backend/` unless stated otherwise.

## Configure and run

Use an isolated database for development. Check both imported local properties and environment settings before startup. Flyway runs automatically. Schedulers and image cleanup default to enabled. Disabling cleanup does not prevent schema migrations.

Install Java 21 or later and Maven 3.9 or later. Copy `application-local.properties.example` to `application-local.properties` only if you do not already have one. Fill in your private settings:

```properties
spring.datasource.url=jdbc:postgresql://YOUR_HOST:5432/YOUR_DATABASE?sslmode=require
spring.datasource.username=YOUR_DATABASE_USER
spring.datasource.password=YOUR_DATABASE_PASSWORD
app.jwt.secret=YOUR_BASE64_ENCODED_RANDOM_SECRET
```

The JWT secret must contain at least 32 random bytes encoded as Base64. For a new database, also set `app.admin.email` and `app.admin.initial-password` with a unique password of at least 12 characters. Startup creates an absent admin and preserves existing accounts and passwords.

```powershell
mvn spring-boot:run
```

Check `http://localhost:8080/api/health`. `PORT` can override the default 8080. Spring imports the ignored local properties file automatically. Alternatively, supply `DB_URL`, `DB_USER`, `DB_PASSWORD`, and `JWT_SECRET` in the environment. Local properties override those environment-backed defaults.

For local PostgreSQL, run `docker compose up -d postgres` from the repository root. Its database, username, and password are all `wellness` on port 5432; use a local JDBC URL without requiring SSL. For Supabase, use your session-pooler connection on port 5432 with SSL.

## Email and account access

Registration requires working email delivery. Members verify their email and need admin approval before signing in. Password recovery uses the same provider. Google OAuth is not used.

For HTTPS email delivery, configure:

```text
MAIL_PROVIDER=brevo
MAIL_ENABLED=true
MAIL_FROM=<verified sender address>
BREVO_API_KEY=<private API key>
```

For local SMTP, use `SMTP_USERNAME`, `SMTP_APP_PASSWORD`, `SMTP_FROM`, and `SMTP_ENABLED=true`. Gmail requires an App Password. The example properties file shows equivalent Spring settings; keep real values private.

## Optional services

| Feature | Backend settings |
| --- | --- |
| Food-photo analysis | `GEMINI_API_KEY`; optional `GEMINI_MODEL` (default `gemini-3.1-flash-lite`) |
| Android push | `PUSH_ENABLED=true`, `SCHEDULERS_ENABLED=true`; `EXPO_ACCESS_TOKEN` if Expo token security is enabled |
| Browser push | Push/scheduler flags above, plus `WEB_PUSH_ENABLED=true`, `WEB_PUSH_PUBLIC_KEY`, `WEB_PUSH_PRIVATE_KEY`, and `WEB_PUSH_SUBJECT=mailto:<support address>` |
| Browser access | `CORS_ALLOWED_ORIGINS` for development; `PWA_ALLOWED_ORIGINS` for exact deployed HTTPS origins |
| Application timezone | `APP_TIME_ZONE` (default `Asia/Kolkata`) |
| Interactive API docs | `API_DOCS_ENABLED=true`, then open `/swagger-ui.html` |

For local food analysis, use `app.gemini.api-key` in the ignored properties file or the backend environment variable. Fixed catalog products bypass AI. Keep provider secrets on the backend. Generate browser-push keys once with `node frontend/scripts/generate-vapid-keys.mjs` from the repository root and retain the pair across deployments.

The frontend README covers Firebase, EAS, and device registration. Push delivery is disabled by default. The backend must stay running for scheduled reminders; database storage alone does not run the scheduler.

## Database and maintenance

Flyway applies SQL and Java migrations at startup. Never edit a migration already applied to a database. PostgreSQL stores accounts, plans, check-ins, protected images, access grants, and notifications. New installations do not receive demo members.

Meal photos expire after seven elapsed days. The worker removes eligible image bytes and thumbnails while retaining posts and nutrition. Profile photos are exempt. The migration purge flag does not disable expired meal cleanup. See the [retention procedure](../docs/operations/index.html#media).

Maintenance tools in `scripts/` are retained for deliberate use:

- `smoke_test.py` checks a running API and creates labeled verification accounts. It requires `WELLNESS_ADMIN_PASSWORD`; optional settings include `WELLNESS_ADMIN_EMAIL` and `WELLNESS_API_URL`.
- `database_admin.py inspect` reports database/account counts. `cleanup-verification` backs up tables and removes explicitly marked verification accounts. `reset-members` deletes member data and must only be used when that reset is intended.
- `memory_benchmark.py` measures runtime memory.

Database backups contain private data. Keep `backups/`, local environment files, and credentials out of Git and retain them during cleanup.

## Tests and packaging

```powershell
mvn test
mvn -DskipTests package
```

Tests use isolated H2 databases and test fixtures. Packaging creates the JAR under `target/`. DevTools watches compiled classes; run `mvn compile` if your IDE does not compile edits automatically.

## Deploy to Railway

Follow the [release and recovery handbook](../docs/operations/index.html) before changing variables. Keep Supabase PostgreSQL. Use private Supabase Storage for new photos after verification. Use the read-only V24 inventory in `scripts/supabase_cutover.py` before switching the existing project. Its V29 linking step requires separate approval. The restored-target utility cannot attach a manifest to its source.

Use `/backend` as the service root. `railpack.json` and `railway.toml` define build and JVM startup settings; remove conflicting dashboard overrides. The health check is `/api/health`.

Set production database credentials, a strong JWT secret, and mail settings in service variables. Set `ADMIN_EMAIL` and `ADMIN_INITIAL_PASSWORD` for the first startup of a new database, then remove the initial password. Enable optional integrations after configuring credentials. Keep `DEMO_SEED_ENABLED=false` and set the intended timezone and allowed browser origins.

Back up the database before production migrations. Verify health, migration completion, authentication/email, uploads, and configured push delivery before releasing the matching frontend.
