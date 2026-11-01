# Railway memory reduction and verification

This is a second optimization pass focused on sustained backend RAM and memory spikes. It follows the daily-care and request-sharing changes in `optimization-2026-11-01.md`.

## Measured comparison

The server and load generator run in separate processes. Measurements below use the actual server process's resident working set, sampled every 250 ms, on Windows with a checksum-verified Eclipse Temurin **21.0.13+9** JRE. Java 21 is Railpack's documented default. These are local measurements, not a claimed Railway invoice reduction.

Both runs use 35 active members, three daily meal slots, 14 days of meal history per member, a profile photo and a meal photo per member, the same five-connection Hikari pool, the same 192 MiB maximum heap, and the same 128 KiB synthetic photo size. After warmup and 20 seconds idle, 35 concurrent workers read dashboard, meals, plans, leaderboard, notifications, profile, meal history, and private photos over real HTTP. Six rounds produce 1,680 measured member requests, plus admin workspace reads. Recovery is observed for 30 seconds without forcing garbage collection.

| Measurement | Before | Optimized |
| --- | ---: | ---: |
| Mean idle resident memory | 387.80 MiB | 295.79 MiB |
| Peak resident memory during load | 417.05 MiB | 319.71 MiB |
| Mean resident memory during recovery | 397.40 MiB | 310.49 MiB |
| Process CPU time for the whole run | 38.50 s | 20.02 s |
| Median member request | 20.18 ms | 14.06 ms |
| 95th-percentile member request | 83.84 ms | 103.59 ms |
| Slowest member request | 133.01 ms | 275.20 ms |
| Member request failures | 0 / 1,680 | 0 / 1,680 |

This run reduced mean idle RSS by about **24%**, recovery RSS by about **22%**, and peak loaded RSS by about **23%**. The latency tail increased slightly while remaining below 300 ms in this fixture. The selected profile favors lower RAM and startup/JIT cost for this small, mostly I/O-bound application. C1 compilation can reduce peak computational throughput on other workloads; the reproducible benchmark is included so the choice can be reassessed as usage changes.

Additional Java 21 verification:

- An extended 120-round run completed **33,600 member requests with zero failures**. Request p95 was **41.22 ms**, maximum **164.06 ms**, and peak loaded RSS **322.04 MiB**. Recovery RSS averaged **317.68 MiB**. This is a local stress check, not a long-duration production soak test.
- With 35 one-MiB images stored inside the fixture's H2 heap, **210 authenticated large-photo downloads completed with zero failures**. Request p95 was **141.02 ms**, maximum **152.11 ms**, and peak loaded RSS **362.47 MiB**. The extra fixture image storage contributes to this process's RAM; production stores the blobs in Supabase.
- The backend regression suite passed **150 tests**, including provider transport lifecycle, partial/full large-photo reads and temporary-file cleanup, size-aware AI admission before byte allocation, and 100-row retention commits.
- The packaged application started on Java 21 with the selected JVM flags against an isolated test database. Health, administrator login, and authenticated performance diagnostics returned HTTP 200; diagnostics confirmed Serial GC. The production jar excludes local configuration and benchmark classes.

Sanitized summaries and JVM flags are preserved in [`railway-memory-results-2026-11-01.json`](railway-memory-results-2026-11-01.json). Raw per-sample measurements remain under the ignored benchmark output directory.

The baseline application classes came from the previously tested packaged backend corresponding to `e61f3bb` / `a39b05c`. Its jar SHA-256 was `27bc8e863c6d0508e107fd1742f1f8bd8c566b3f66fc4ff338d123eeda44b2ef`. The Java 21 JRE archive SHA-256 was `2332c0b4cff6bed722da3567c91d5e47568bcba863fa4945d0a8d6fc76158628`; it was downloaded from the official Adoptium GitHub release and checked against its published checksum. The isolated JRE lives under ignored `backend/target`, and no system-wide Java installation was changed.

## Changes

- **JVM:** `railway.toml` starts at 32 MiB instead of 64 MiB, uses Serial GC, lowers the heap free ratios, permits immediate heap shrinking at collection, and uses C1 compilation. The maximum heap remains 192 MiB, preserving room for busy requests. Existing metaspace, direct-memory, code-cache, processor-count and stack limits remain in place. No periodic forced garbage-collection task was added.
- **Provider HTTP clients:** Gemini, Brevo, Expo and browser push share one lazily created client. Its executor has three workers, a bounded queue, idle worker expiration, no automatic redirects, and explicit shutdown. A PWA-only instance no longer starts a separate unused Expo selector/client. Unconfigured AI and mail do not eagerly create their provider transports. Per-provider request timeouts and existing push encryption are retained.
- **Large photos:** photos above 256 KiB spool to a temporary file when their response stream opens. JDBC and its blob buffer are released before sending the file to a slow phone. The file is deleted when the stream closes, including partial/range responses and aborts. Small photos keep the existing fast in-memory path. Authorization still runs before a resource is returned. No public photo cache, permanent volume, or additional storage service is introduced. The PostgreSQL driver can still allocate a bytea buffer while fetching a large blob; this change prevents retaining that buffer throughout the client's download, rather than claiming zero-copy database access.
- **AI admission:** concurrency remains at most two analyses, with an additional size-aware reservation for image/base64/JSON/HTTP allocations. Two 10 MiB photos cannot enter analysis simultaneously. Busy requests are rejected before their bytes are read, and all reservations are released on success or failure.
- **Retention:** old meal posts are removed in batches of at most 100, committing each batch before loading the next. A catch-up cleanup no longer loads all expired posts into one persistence context.
- **Metadata and idle caches:** Hibernate's query-plan cache is capped at 128; Tomcat's processor cache at 24 instead of its default 200; keep-alive timeout is 20 seconds. The custom Swagger/OpenAPI bean is only initialized when API documentation is enabled.
- **Live verification:** `GET /api/admin/performance` now includes Linux process RSS, cgroup memory usage/limit when available, and GC counters. A five-minute `Runtime memory` log reports these counters with heap and thread use, starting one minute after startup. This captures total container memory that heap-only diagnostics miss. Missing Linux/cgroup files are handled gracefully on other platforms. Disable the periodic log with `MEMORY_REPORT_ENABLED=false`; change its interval with `MEMORY_REPORT_INTERVAL_MS`.

The small report caches added in the first pass remain bounded. Their purpose is to avoid simultaneous duplicate database/report work; removing all caches can increase allocation pressure and request latency.

## Reproduce safely

The fixture forcibly uses an isolated H2 database, disables account email and external push transports, disables the local configuration import, binds to `127.0.0.1`, and uses synthetic data and test-only JWTs. It does not read or mutate Supabase member data. Its temporary local fixture tokens are removed after the run. The Python client runs outside the measured JVM.

From `backend`:

```powershell
mvn test-compile dependency:build-classpath -Dmdep.outputFile=target/memory-classpath.txt -Dmdep.includeScope=test
python -m pip install psutil
python scripts/memory_benchmark.py --profile serial-c1 --label optimized
```

`--java PATH` selects a runtime without changing `JAVA_HOME`; `--rounds 120` runs 33,600 member reads; `--photo-bytes 1048576 --photos-only` exercises large-photo delivery. JSON samples and logs are written under ignored `target/memory-benchmarks`. `--classes` can select separately compiled baseline application classes; changing JVM flags alone on the optimized classes is not a code-before/code-after comparison.

Do not compare the Windows Oracle PATH launcher process: it can stay around 10 MiB while the actual JVM runs as its child. The script selects `JAVA_HOME/bin/java` directly (or an explicit runtime) to measure the real server. Early exploratory launcher samples were discarded. The reference measurements above also exclude an earlier in-process load-generator experiment.

## Deployment and actual billing

Use the start command in `backend/railway.toml`; check Railway for a service-level Start Command override that might supersede it. Keep one replica for the existing in-process live signals. `RAILPACK_JDK_VERSION=21` can explicitly pin the documented default. JVM heap limits do not equal total service memory limits.

After deployment, use Railway's Memory/CPU graph and `Runtime memory` logs over comparable idle and active periods. Linux container memory can include native allocations and filesystem page cache that Windows process RSS does not measure. H2 also lives inside the benchmark process whereas the production Supabase database does not. Network distance, provider latency and PostgreSQL behavior are outside this local benchmark. These limits do not invalidate the measured local reduction, but they prevent treating its percentages as a guaranteed production billing saving.

A Railway integration was found but was not installed/connected during the local work. Installing and connecting it is required to inspect the private live service's deployment, settings and billing metrics from this session. The Hobby subscription minimum is separate from resource usage: reducing usage does not reduce that minimum fee.

References: [Oracle Java 21 JVM options](https://docs.oracle.com/en/java/javase/21/docs/specs/man/java.html), [Railpack Java version selection](https://railpack.com/languages/java/), [Adoptium API and checksum verification](https://adoptium.net/installation/ci-scripts), [Railway pricing](https://docs.railway.com/pricing/plans), [Railway runtime metrics](https://docs.railway.com/observability/metrics).
