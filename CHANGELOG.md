# Changelog

All notable changes to this project are documented in this file. The format
follows [Keep a Changelog](https://keepachangelog.com/en/1.1.0/), and the project
uses [Semantic Versioning](https://semver.org/spec/v2.0.0.html).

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

[0.2.2]: https://github.com/NRngnl/api-test-orchestrator/compare/v0.2.1...v0.2.2
[0.2.1]: https://github.com/NRngnl/api-test-orchestrator/compare/v0.2.0...v0.2.1
[0.2.0]: https://github.com/NRngnl/api-test-orchestrator/compare/v0.1.6...v0.2.0
[0.1.6]: https://github.com/NRngnl/api-test-orchestrator/releases/tag/v0.1.6
