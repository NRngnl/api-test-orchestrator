# Changelog

All notable changes to this project are documented in this file. The format
follows [Keep a Changelog](https://keepachangelog.com/en/1.1.0/), and the project
uses [Semantic Versioning](https://semver.org/spec/v2.0.0.html).

## [0.3.0] - 2026-12-13

### Added

- `--queue-dir <dir>` dynamic work-stealing queue for parallel workers sharing a
  directory: schedules features longest-first with atomic file claims, reuses
  one HTTP pool and `callSingle` cache per worker, keeps per-feature heap usage
  O(1), and safely merges `--write-timings` using a file lock and atomic rename.
- `karate.mockPorts` startup pre-reservation so fixed mock ports are held by
  non-listening `SO_REUSEADDR` placeholder sockets before apps or DB pools start.
- Batch database helpers `insertRows` and `truncateTables` on `DatabaseFacade`
  and `FeatureBridge` (`ato.helpers()`).
- `skills/api-test-orchestrator/references/ci-and-suite-optimization.md` guide
  for migrating and optimizing CI suites and configs.

### Changed

- Compiled and built on Java 27 (`maven.compiler.release=27`, Corretto 27 CI and
  runner image) and removed the unused GraalVM native profile and script.
- Replaced reflection-based mock wrappers with `NettyMockServer` on shared
  daemon Netty `EventLoopGroup`s with in-place `MockHandler` hot-swap on
  compatible fixed-port restarts, cached `SslContext` and parsed `Feature` ASTs,
  heap-preferring `AdaptiveByteBufAllocator`, and instant zero-quiet-period stop.
- Shared a lazy pooled Apache HttpClient 5 connection manager
  (`PooledHttpClientFactory`) across Karate scenarios with per-scenario isolated
  cookies, timeouts and redirects, plus lazy system/trust-all TLS initialization.
- Tuned Corretto 27 runner defaults in `docker/runner/entrypoint.sh`
  (`-XX:+UseCompactObjectHeaders`, `-XX:+UseSerialGC`, bounded young generation
  and heap free ratios, `-Xss384k`, and `-XX:TieredStopAtLevel=1` on `<= 2`
  effective cgroup CPUs), all overridable via `JAVA_OPTS`, and skipped redundant
  `update-ca-trust` runs when the certificate hash is unchanged.
- Replaced `java.net.http.HttpClient` in `HealthProbe` with `HttpURLConnection`,
  switched `ManagedApp` health polling to progressive backoff, stopped retaining
  `LogTail` once healthy, bounded `RequestLogCorrelator` per-request events,
  and replaced the extra `ObjectMapper` in `ApiLogFormatter` with
  `JsonStringEncoder`.
- Parallelized multi-database `WorkerDatabases.prepare()` with cross-database
  dependency ordering, a single shared `GET_LOCK` session, batched `SchemaCloner`
  clones (`LOCK IN SHARE MODE`), MySQL Connector/J hot-path properties, and a
  bounded LRU cache in `QualifierRewritingDatabase`.
- Evicted finished top-level features from Karate `callOnce`/`setupOnce` caches,
  disabled `backupReportDir` and unnecessary step-log/call-result retention by
  default, weighted unknown features by file size in `--shard` / `--queue-dir`,
  and ordered `--threads > 1` features longest-first.

### Fixed

- Hardened mock port probing across IPv4 and IPv6 (`127.0.0.1` + `::1`),
  preserved `100 Continue` while sending `Connection: close` on all non-1xx
  responses, protected running dynamic-port mocks from fixed-port collisions,
  cleaned delayed-response listeners, and added bounded leak-free bind retries.
- Kept blocking subprocess pipe readers on daemon platform threads to prevent
  virtual-thread carrier starvation on 2-vCPU CI runners during app shutdown and
  mock handling.
- Set `READ COMMITTED` on template metadata lock sessions to prevent InnoDB
  gap-lock deadlocks when multiple logical database templates load concurrently.

## [0.2.2] - 2026-12-10

### Fixed

- In worker mode, apps that read the worker databases through a real replica
  could start before the replica had them. With the new `mysql.replicaJdbcUrl`,
  ato waits up to 60 s for the replica to apply the primary's binary log
  position before any app starts, and fails the run with a clear error when the
  replica is unreachable, not replicating, too slow, or binary logging is off.
  Reading the position needs `REPLICATION CLIENT` on the primary.

## [0.2.1] - 2026-12-10

### Added

- `skills/api-test-orchestrator/SKILL.md`, an agent skill that teaches coding
  agents how to set up, run and debug ato suites. The README links it.

## [0.2.0] - 2026-12-09

### Added

- `apps` config section: start several apps from one config, in `dependsOn`
  order, with HTTP health checks, layered environment (inherited, `envFile`,
  `environment`, `dbEnv`), a `[<name>]` log prefix and `ato.apps().url(name)`.
  An app that crashes during the run makes the exit code non-zero.
- Per-worker databases: `--worker n` clones each logical database from a
  template into `<logical>_w<n>` on a shared MySQL instance, and
  `docker/per-worker-mysql` starts one MySQL primary and replica per worker.
  `ato.dbName()` and `--drop-worker-databases`.
- `--shard k/n` with `--timings` and `--write-timings` for balanced CI shards,
  `--threads`, and a report directory per shard or worker.
- `karate.mockStopMode` (`fast` or `wait`) and `karate.mockKeepAlive`.
- A warning for each `@parallel=false` tag, which Karate v2 ignores.
- `examples/orders-billing`, a runnable two-app example.

### Changed

- Karate 2.1.4 and the latest stable libraries, plugins and CI actions. The
  runner image runs on Corretto 27, pinned by digest.
- `--config` now reaches features through `ApiTestOrchestrator.fromEnvironment()`.
  When `--config` and `ATO_CONFIG` name different files, `--config` wins and a
  warning names both.
- Mocks send `Connection: close` by default, so a same-port restart works with a
  pooled client.
- The CLI caps Netty event loop threads at 2 unless `io.netty.eventLoopThreads`
  is set.
- On SIGTERM or SIGINT, ato stops every started app and mock.

### Fixed

- `stop()` returns only after the mock listener is gone, and `start()` waits for
  our own closing listener instead of failing.
- Fixed mock ports no longer stall for about 60 s after a probe connected to
  itself; ato keeps a placeholder socket on each fixed mock port.
- A connection accepted while a mock stops is closed instead of hanging the
  client.
- Tests no longer fail on slow or loaded machines.

## [0.1.6]

- JDBC pools are shared per target for the life of the process.

[0.3.0]: https://github.com/NRngnl/api-test-orchestrator/compare/v0.2.2...v0.3.0
[0.2.2]: https://github.com/NRngnl/api-test-orchestrator/compare/v0.2.1...v0.2.2
[0.2.1]: https://github.com/NRngnl/api-test-orchestrator/compare/v0.2.0...v0.2.1
[0.2.0]: https://github.com/NRngnl/api-test-orchestrator/compare/v0.1.6...v0.2.0
[0.1.6]: https://github.com/NRngnl/api-test-orchestrator/releases/tag/v0.1.6
