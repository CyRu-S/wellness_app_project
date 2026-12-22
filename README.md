# Mr_Care

Mr_Care helps members follow their wellness plans and gives coaches a shared view of meals, hydration, movement, and progress. It includes an Expo mobile/web app and a Spring Boot API backed by PostgreSQL.

## What you need

Install Node.js 22.13 or later, Java 21 or later, and Maven 3.9 or later. You also need PostgreSQL, either an existing Supabase database or the optional local Docker service.

## Run locally

Use a dedicated development database. Starting the API automatically applies Flyway migrations and can permanently delete expired photos. Check the imported local properties before starting. For production, open the [release and recovery handbook](docs/operations/index.html) in a browser.

1. Copy `backend/application-local.properties.example` to `backend/application-local.properties` if you do not already have one. Fill in the database credentials and a unique Base64 JWT secret containing at least 32 random bytes.
2. For a new database, configure the initial admin email/password. Set up email delivery to use registration and password recovery. Follow the [backend instructions](backend/README.md).
3. Start the API:

   ```powershell
   cd backend
   mvn spring-boot:run
   ```

4. Open another terminal and start the client:

   ```powershell
   cd frontend
   npm ci
   npm run web
   ```

Check the API at `http://localhost:8080/api/health`. For Android development, API addresses, notifications, and production builds, follow the [frontend instructions](frontend/README.md).

For local PostgreSQL, run `docker compose up -d postgres` from the repository root. The compose service creates database `wellness` on port 5432 with username and password `wellness`, matching the backend defaults. Update your private local configuration if it currently points elsewhere. These credentials are for local development only.

## How accounts work

Members register with email/password, verify their email, and wait for admin approval before signing in. Admins assign plans and water targets, review check-ins, manage shared access, and send nudges. Google sign-in is not part of the current application.

PostgreSQL stores application records and legacy photos. The API supports private Supabase Storage for new photos. Meal images expire 168 hours after posting. Scheduled cleanup preserves meal records, nutrition, accounts and profile photos. Startup applies Flyway migrations and creates a missing admin without populating sample members.

## Project layout

| Location | Purpose |
| --- | --- |
| `frontend/` | Expo app, shared UI, PWA support, and client tests |
| `backend/` | API, authentication, notifications, migrations, and API tests |
| `scripts/` | Local development utilities |
| `docker-compose.yml` | Optional local PostgreSQL service |

## Check your changes

From `backend/`:

```powershell
mvn test
mvn -DskipTests package
```

From `frontend/`:

```powershell
npm run lint
npm test
```

The default backend tests use H2. Optional integration checks use isolated PostgreSQL and an S3 emulator. See the [release checklist](docs/operations/index.html#decision) and [read-only database inventory](docs/operations/inventory.sql).

## Private files

Keep local configuration, API keys, signing keys, database exports, and backups out of Git. `EXPO_PUBLIC_*` values are embedded in the client and must never contain secrets. Preserve database backups and local environment files when cleaning build output.

## Contributors

- [Arpan Dutta (@CyRu-S)](https://github.com/CyRu-S)
- [A.V.S Swathi Sree (@sreeswathi418-ops)](https://github.com/sreeswathi418-ops)
