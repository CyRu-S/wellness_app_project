# Daily care, meal plan delegation, and performance

Implemented November 1, 2026. Deploy the backend before the frontend. This work changes source code and local build artifacts; it does not change the live Railway, Supabase, or Vercel services.

## Behavior

- Attention reads use the configured application day's start and end in SQL. Old unresolved events are resolved by the reminder job, which no longer recreates yesterday's missed meals or hydration alerts. Expired alert IDs cannot be nudged. Responses include an expiry timestamp so an open admin/shared screen can hide yesterday's items.
- Member inbox reads exclude yesterday's nudges. Newly queued nudges expire no later than the next local midnight. Other account notification history is retained.
- The former Meals filter is now Lunch and matches lunch alerts only. Herbalife products have their own category and filter; the All view retains other current-day meal alerts. Both filters remain available when empty.
- Add water submits 1,000 ml and optimistically displays 1 L. Historical millilitre logs and hydration goals retain their existing values; the API's internal 250 ml display units remain compatible with older clients.
- Admin > Member access > select a member: enable viewing and/or editing meal plans, then select the members they may access. Edit permission includes viewing. Viewing alone cannot save, convert, or restore plans. Server authorization checks the grant and current permission for each operation. Existing edit permissions continue working; new view-only access defaults to disabled.

## Performance changes

- A bounded Caffeine snapshot shares the leaderboard calculation across accounts. Viewer identification is applied separately to each response. The admin workspace also uses a bounded snapshot. Each cache holds at most four date-keyed entries and expires after three seconds; committed HTTP mutations invalidate both before signalling clients. Authentication and permission decisions are never cached.
- The browser API client now shares simultaneous network-only reads, invalidates refreshes by path, and avoids retrying a failed read when an offline fallback exists. Initial stream readiness no longer repeats the focus load. Global change broadcasts coalesce over 1.5 seconds; notification signals target the recipient.
- Bulk priority nudges run two requests at a time. A timed-out or overloaded workspace request no longer fans out into more expensive fallback reads.
- PWA private photos reuse a per-tab, account-scoped blob cache: at most 48 photos / 16 MiB retained, at most three downloads simultaneously, 20-second download timeout. Every mounted image owns its object URL. Logout clears blobs and aborts downloads; old in-flight work cannot repopulate a cleared cache. Photos are not stored in public service-worker/CDN caches.
- Existing encrypted device storage still provides fast startup and offline read fallback. API responses and startup snapshots are checked against the Kolkata day so yesterday's daily state cannot be restored as today's. Browser fallback memory is bounded to 100 entries. Daily notification reads refresh on the foreground heartbeat when the day changes.
- Dashboard reads no longer update the user's presence row; the dedicated presence heartbeat handles that write.
- The default HTTP worker limit is reduced from 64 to 24, with a bounded accept queue. Hikari remains at five database connections by default and waits up to eight seconds for a connection. Database connection, socket, and JPA query timeouts are bounded. Multipart uploads spill to temporary disk rather than retaining the multipart body in memory. Existing response compression and Railway JVM caps remain in place.
- V24 adds the view permission and the index supporting current-day care reads. No historic water values are rewritten.

## Verification and free monitoring

The regression suite includes midnight expiry, stale alert rejection, Herbalife classification, view-only authorization and revocation, photo cache isolation, queued download limits, logout races, and optimistic 1 L water updates.

Validation: 145 backend tests and 186 frontend tests passed; frontend lint and the production web export/PWA artifact verifier passed. The final local web export uses the backend URL documented in `deployment.md`. No live authentication or production load test was performed.

`ConcurrentReadCacheIntegrationTests` launches 35 concurrent authenticated HTTP reads with a five-connection H2 pool and Caffeine enabled. All return 200 and share one leaderboard calculation. A subsequent 1 L write invalidates that cache. This verifies request sharing and concurrency locally, not production PostgreSQL latency or a measured Railway RAM saving. The ordinary integration fixtures disable caching so mutable direct-service tests remain deterministic.

The authenticated `GET /api/admin/performance` endpoint reports JVM heap used/committed/max bytes, non-heap usage, thread count, uptime, Hikari active/idle/waiting/max connections, and cache hits/misses/loads. It contains no member data, is restricted to administrators, and returns `Cache-Control: no-store`. JVM heap numbers do not include every byte charged to the container: compare them with Railway's process/container memory chart.

## Rollout and hosting configuration

1. Deploy the backend and verify V24 completes before publishing the PWA. No manual SQL is needed when normal Flyway startup runs.
2. Set the PWA's existing `EXPO_PUBLIC_WEB_API_URL` to the real public HTTPS backend URL ending in `/api` before building on Vercel. Local build verification can use a placeholder URL; do not upload that placeholder artifact.
3. Keep one backend instance for the existing in-process live-update transport. Adding replicas requires shared invalidation/event delivery; a load balancer alone will not synchronize their streams.
4. Keep Railway and Supabase in nearby regions. A persistent Java backend can use a direct connection where reachable, or the Supabase session pooler. If choosing transaction pooling, follow Supabase's prepared-statement guidance and configure pgJDBC accordingly (`prepareThreshold=0` when server-side prepared statements are unsupported). Do not blindly switch a working database URL or increase pool sizes.
5. The defaults can be tuned with `DB_POOL_SIZE`, `DB_CONNECTION_TIMEOUT_MS`, `HTTP_MAX_THREADS`, `HTTP_MAX_CONNECTIONS`, and `HTTP_ACCEPT_COUNT`. Start with five database connections and 24 HTTP workers. Review pool waiting, response timings, memory, and restarts before increasing them. Keep the existing 192 MiB heap cap until production measurements justify another value.
6. Compare Railway memory/CPU/restarts and browser Network timings before and after deployment. Look at both warmed navigation and first load, and check simultaneous photo views and check-ins. If `databasePool.waiting` stays positive, investigate slow queries, region distance, locks, and image traffic before adding connections.

No new paid infrastructure is required. Deployment settings, real database plans, cold starts, and Supabase resource limits can still affect production latency. The production environment was not profiled or changed during this implementation.

## Research references

- [Spring Boot caching and Caffeine configuration](https://docs.spring.io/spring-boot/reference/io/caching.html)
- [Supabase connection modes and persistent-backend pooling guidance](https://supabase.com/docs/guides/database/connecting-to-postgres)
- [Supabase connection pooling and limits](https://supabase.com/docs/guides/database/connecting-to-postgres/pooling-and-limits)
- [Railway metrics and the distinction between infrastructure and application metrics](https://docs.railway.com/observability/metrics)
- [PWA service-worker and HTTP cache strategies](https://web.dev/articles/service-worker-caching-and-http-caching)
- [Vercel cache headers for immutable public assets](https://vercel.com/docs/caching/cache-control-headers)
