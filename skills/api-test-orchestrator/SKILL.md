---
name: api-test-orchestrator
description: Run, write, migrate, and optimize API scenario tests with api-test-orchestrator (ato), a Java 27 CLI that starts one or more apps, mock HTTP servers and MySQL fixtures around the Karate v2 engine. Use it when asked to write, optimize, or run Karate API tests with ato, speed up CI runs, test several apps together, run a suite in parallel workers or CI shards, mock an external HTTP service in a Karate test, eliminate mock bind failures, or debug an ato run (config, ports, worker databases, exit codes).
---

# api-test-orchestrator (ato)

ato runs Karate v2 feature files on Java 27. Java owns the apps, mocks, databases and logs. Features call a Java facade named `ato` through a thin `karate-config.js`.

For migrating an existing suite or squeezing maximum speed out of low-CPU CI runners (config, mocks, DB batching, replica sync, sharding, JVM flags), follow [references/ci-and-suite-optimization.md](references/ci-and-suite-optimization.md).

## How a run works

1. The CLI loads one config file (YAML, JSON or TOML) given with `--config`. `${VAR}` in the file is replaced from environment variables and JVM system properties. A variable that is not set fails the load with `Missing config variable: VAR`.
2. It optionally prepares worker databases, starts the configured apps in dependency order, and waits until each is healthy.
3. It runs Karate over the feature paths from the command line, else from `karate.defaultPaths` (default `src/test/java`).
4. It stops the apps and mocks, prints `[engine] features=... failed=...` and exits 0 only if every scenario passed and no app crashed.

Normal use is the runner image (Corretto 27, with low-memory CI defaults `-XX:+UseCompactObjectHeaders -XX:+UseSerialGC -XX:MinHeapFreeRatio=10 -XX:MaxHeapFreeRatio=20 -XX:MaxRAMPercentage=15 -XX:MaxNewSize=64m -XX:MetaspaceSize=48m -Xss384k` plus `-XX:TieredStopAtLevel=1` on `<= 2` effective cgroup CPUs, all overridable via `JAVA_OPTS`), which contains the CLI jar and the MySQL driver. Its entrypoint runs `java $JAVA_OPTS -cp "$ATO_CLASSPATH" ...ApiTestOrchestratorCli "$@"`, so arguments are CLI options. The default `ATO_CLASSPATH` includes `/mocks`, `/shareutils` and `/app`, so `classpath:foo.feature` finds `/mocks/foo.feature`. With no arguments it runs `--config /app/api-test-orchestrator.yml`.

```bash
docker run --rm -v "$PWD":/work -w /work ghcr.io/nrngnl/api-test-orchestrator:latest --config /work/ato.yml /work/features
```

Add `--network` or `-e` flags so the container reaches MySQL, and mount mock features at `/mocks`. The apps are child processes of ato, so `command` paths and `baseUrl` (`localhost`) refer to the runner container: mount or install the app binaries in it.

## Minimal setup

`karate-config.js` in the directory named by `karate.configDir`:

```javascript
function fn() {
  const Framework = Java.type("io.vtz.apitest.interfaces.facade.ApiTestOrchestrator");
  return { ato: Framework.fromEnvironment() };
}
```

`ato.yml`:

```yaml
apps:
  orders:
    command: [/opt/orders/server]
    baseUrl: http://localhost:8081
    healthPath: /health
    environment: { PORT: "8081" }
karate:
  configDir: /work
  workingDir: /work
  outputDir: /tmp/report
  threads: 1
  defaultPaths: [/work/features]
```

A feature starts with `* url ato.apps().url('orders')`.

`fromEnvironment()` reads the config path from the `ato.config` system property, then from `ATO_CONFIG`. With neither it uses defaults, plus a database target when `ATO_JDBC_URL` is set. The CLI sets `ato.config` from `--config`, and an explicit `--config` wins over `ATO_CONFIG` or `-Dato.config` (one `[engine:warn]` line names both paths). Karate runs `karate-config.js` once per scenario, so `ato` is built per scenario. Database pools are shared for the process, so this does not leak connections.

## Worked example

`examples/orders-billing` is a runnable suite: two apps (orders depends on billing), one MySQL, one payment mock, three features, and a two-worker run. It needs Docker with Compose. Copy it to start a suite, and read its `api-test-orchestrator.yml`, `features/` and `mocks/` first.

```bash
examples/orders-billing/run.sh           # builds ato-runner:example if missing, runs one worker
examples/orders-billing/run.sh workers   # --worker 1 and --worker 2 in parallel containers
```

## Decision guide

**apps or api.** Use `apps` for any new suite, with one or more entries. The legacy `api` key is one app named `api` with a TCP health check on `healthUrl`. Setting both `api` and `apps.api` fails with `Config defines both 'api' and 'apps.api'`. Use `dependsOn` when one app needs another healthy first. Independent apps start in parallel.

**Parallel workers: shared instance or one MySQL per worker.**

| Situation | Use |
| --- | --- |
| Suite uses ato facades for SQL, apps read database names from environment keys | `--worker <n>` on one MySQL. ato clones every database under `databases` as `<name>_w<n>` |
| Features open their own JDBC connections to fixed database names | MySQL per worker |
| Suite depends on server-wide state: `SET GLOBAL`, named locks, `performance_schema`, `MASTER_POS_WAIT` | MySQL per worker |
| Suite needs a real replica | `--worker` on one primary and replica with `mysql.replicaJdbcUrl`, or MySQL per worker (`docker/per-worker-mysql/compose.yml`) when the suite cannot share one server |
| One worker, or workers that never touch the same rows | no `--worker` |

With per-worker MySQL, run each suite container on that worker's Compose network (`--network ato-w3_default`) and without `--worker`, and leave out `databases`. ato then leaves every name alone.

**Shards, dynamic queues, or workers.** `--shard k/n` splits the feature files statically across CI runners. `--queue-dir <dir>` distributes features dynamically (longest-first, atomic claim) across workers sharing a directory for zero idle tail and O(1) per-feature heap retention. `--worker n` isolates databases. Combine `--worker n` with either `--shard k/n` or `--queue-dir <dir>` when workers share one MySQL.

**Threads.** `--threads n` overrides `karate.threads` (default 1) and must be at least 1. When `threads > 1` on filesystem paths without `--shard`/`--queue-dir`, ato automatically sorts features longest-first. Several scenarios running at once in one process share fixed mock ports and the process-wide mock registry (see pitfalls). Keep 1 unless mocks use dynamic ports or distinct fixed ports per scenario.

## Apps

```yaml
apps:
  orders:
    command: [/opt/orders/server]
    workingDir: /opt/orders
    envFile: /opt/orders/.env
    environment: { PORT: "8081" }
    dbEnv: { ORDERS_DB_NAME: orders }
    baseUrl: http://localhost:8081
    healthPath: /health
    dependsOn: [billing]
```

- `command` and `baseUrl` are required. Defaults: `healthPath` `/`, `healthTimeout` 30 seconds, `healthIntervalMillis` 250, `stopGraceSeconds` 5.
- Healthy means `GET baseUrl + healthPath` returns below 500: a 404 is healthy, a 503 is not.
- Environment precedence for an app, lowest to highest: inherited environment, `envFile`, `environment`, `dbEnv`. `dbEnv` maps an environment key to a database name and is the only place worker renaming happens.
- An app that exits before it is healthy fails the run before Karate starts, with its name, exit code and last output lines. An app that exits during the run prints one `[engine:error]` line and makes the exit code non-zero without interrupting the run.
- Output lines are prefixed `[<name>] `. `--no-api` starts no apps.

## Worker databases

```yaml
mysql:
  jdbcUrl: jdbc:mysql://${DB_HOST}:3306/
  username: ${DB_USER}
  password: ${DB_PASSWORD}
databases:
  orders:
    initSql: [db/orders/schema.sql]
  billing:
    initSql: [db/billing]
database:
  defaultName: orders
  targets:
    orders:
      jdbcUrl: jdbc:mysql://${DB_HOST}:3306/orders
      username: ${DB_USER}
      password: ${DB_PASSWORD}
```

- With `--worker n`, ato loads `initSql` into a template `<name>_tpl` once per MySQL instance, then drops and recreates `<name>_w<n>` from it on every start. It never changes the logical database `<name>`.
- `initSql` files must not contain `USE`, `CREATE DATABASE`, `DROP DATABASE` or `DELIMITER`. A table named like a logical database is refused. Logical names must not end in `_w<digits>` or `_tpl`, and `ato_meta` is reserved.
- The worker name reaches: `dbEnv` values, `database.targets` whose JDBC URL names exactly a logical database, `execCmd` children (renamed `dbEnv` keys of all apps), and SQL run through `ato.db(...)` or the helpers (`orders.items` becomes `orders_w3.items`). `insertSafe` and `truncateTable` take plain table names. For SQL built by hand use `ato.dbName('orders')`, which returns `orders_w3`.
- Map every environment key that holds a database name in `dbEnv`. With `--worker`, ato warns `app '<name>' has no dbEnv` for any app without it, because that app keeps using the shared logical databases.
- If apps read the worker databases through a real replica, add `replicaJdbcUrl` (same user and password) under `mysql`. After creating them, ato waits up to 60 seconds for the replica to apply the primary's binary log position and fails the run, naming the replica URL, if it cannot be reached, is not replicating, or is too slow.
- A worker number is used by one process at a time. `--drop-worker-databases` drops only that worker's databases and exits without running tests. Outside the CLI, set `-Dato.worker=<n>`.

## Facade API for features

Exact signatures. `db` is a name from `database.targets`; the default is `database.defaultName`.

| Call | Returns |
| --- | --- |
| `ato.apps().url(String name)` | base URL string, throws `App is not configured: <name>` |
| `ato.apps().names()` | list of app names |
| `ato.db()` / `ato.db(String name)` | `DatabaseFacade`, throws if not configured |
| `ato.dbNames()` | set of target names |
| `ato.dbName(String logicalName)` | physical name (`orders_w3` with `--worker 3`) |
| `.query(String sql)` / `.query(String sql, List params)` | list of row maps |
| `.execute(String sql)` / `.execute(String sql, List params)` | affected row count |
| `.insertSafe(String table, Map row)` / `.insertSafe(table, row, List ignoreKeys)` | inserted row map with the generated `id` |
| `.insertRows(String table, List rows)` / `.insertRows(table, rows, List ignoreKeys)` | list of inserted row maps using one connection and JDBC batching |
| `.truncateTable(String table)` / `.truncateTables(List tables)` | void (`truncateTables` batches on one connection) |
| `ato.mocks().start(Map options)` / `.start(String feature)` | `RunningMockServer` with `id()`, `feature()`, `port()`, `ssl()`, `url()` |
| `ato.mocks().stop(String id)` / `.stopAll()` | void |
| `ato.mocks().runningServers()` | list of `RunningMockServer` |
| `ato.mocks().setVariable(int port, String key, Object value)` / `.getVariable(int port, String key)` | set or read a mock's variable |
| `ato.process().execCmd(Map options)` | `CommandResult` with `exitCode()` and `output()` |
| `ato.date()` | `sqlDate(y,m,d)`, `sqlTimestamp(y,mo,d,h,mi,s)`, `sqlDateFromString(s)`, `sqlTimestampFromString(s)`, `sqlTimestampAdd(ts,y,mo,d,h,mi,s)`, `format(value, pattern)` |
| `ato.ids()` | `randomString()`, `randomString(int length)` |
| `ato.checksum()` | `md5(String)`, `sha256(String)` |

`ato.helpers()` is a bridge with flat names for suites that already use global helpers: `dbQuery([db,] sql)`, `dbUpdate([db,] sql)`, `insertSafe([db,] table, row[, ignoreKeys])`, `insertRows([db,] table, rows[, ignoreKeys])`, `truncateTable([db,] table)`, `truncateTables([db,] tables)`, `startMockServer(opts)`, `stopMockServer(int port)`, `stopAllMockServers()`, `execCmd(opts)`, `isBefore(a,b)`, `isAfter(a,b)`, plus date, checksum and random-string helpers. Prefer the `ato.*` calls above in new features.

`database.defaults`, `database.tableDefaults` and `database.generatedColumns` (also per target) fill columns that `insertSafe` leaves out.

### Mocks

```gherkin
* def payments = ato.mocks().start({ feature: 'classpath:payment-provider.feature', port: 9090 })
* configure afterScenario = function() { ato.mocks().stop(payments.id()) }
```

Options for `start(Map)`: `feature` (or `mock`, required), `port` (0 or absent picks a free port, read it from `port()`), `ssl` (default false), `certPath`/`cert` and `keyPath`/`key` (default to `ATO_MOCK_SSL_CERT_PATH` and `ATO_MOCK_SSL_KEY_PATH` when `ssl` is true), `pathPrefix`, `javaBridgeEnabled` (true), `requestExpressionsEnabled` (true), `args` (map given to the mock feature as arguments).

Starting a mock on a fixed port that another mock already holds hot-swaps the `MockHandler` in place when TLS and `keepAlive` settings match (no socket close/re-bind or `TIME_WAIT`), or stops the old mock first when transport settings change.

A mock feature is a Karate mock, for example:

```gherkin
Feature: payment provider
Scenario: pathMatches('/charges') && methodIs('post')
* def response = { id: '#("charge-" + request.orderId)', status: 'approved' }
```

### execCmd

```gherkin
* def batch = ato.process().execCmd({ args: ['/go/bin/batch'], envFile: '/app/.env', env: { BATCH_ID: '2' }, logPrefix: '[batch] ', timeoutSeconds: 600 })
* match batch.exitCode() == 0
```

`args` is required and runs without a shell. `timeoutSeconds` defaults to 600 and must be a whole positive number. Stdin is closed. Output goes through the API log formatter with `logPrefix` (default `[batch] `).

Environment precedence for `execCmd`, lowest to highest: `envFile` entries, the parent process environment, worker-renamed `dbEnv` keys, then `env`. For apps, `envFile` beats the inherited environment. For `execCmd`, the parent environment beats `envFile`. `environment` (apps) and `env` (`execCmd`) win over the inherited environment in both.

## Rules and pitfalls

- `@parallel=false` is ignored by Karate v2. Use `@lock=<name>` on scenarios that must not overlap. The CLI prints `[engine:warn] <file>:<line> @parallel=false is ignored ...` for each tag line and does not fail the run.
- `karate-config.js` runs once per scenario. Keep it thin, with no side effects such as inserting rows.
- `ato.mocks().stopAll()` stops every mock in the JVM, including mocks of other scenarios running on other threads. With `threads > 1`, stop only the mocks the scenario started, by `id`.
- Mocks send `Connection: close` and close the channel after flush on all non-1xx responses (including 200, 404, 500, CORS preflight and `karate.proceed()`, while passing `100 Continue` through untouched), so a scenario can stop a fixed-port mock, start it again on the same port, and call it with the same HTTP client without `NoHttpResponseException` or `Connection reset` noise. A `Connection` header set by the mock feature is kept. Setting `karate.mockKeepAlive: true` restores keep-alive.
- `karate.mockStopMode`: `fast` (default) closes the listener and active channels immediately on a shared Netty `EventLoopGroup` and returns once the port refuses connections and can be bound again, for at most 70 seconds. `wait` also waits for in-flight handler tasks to finish and releases outbound clients such as those used by `karate.proceed()`. If the port is still held after the wait, `stop` throws and the mock is dropped from the registry.
- On Linux, ato binds a non-listening `SO_REUSEADDR` placeholder socket to each fixed mock port and keeps it until the process exits so the kernel never hands the port to an outbound connection. Configure `karate.mockPorts: [...]` to pre-reserve fixed mock ports at startup before DB pools or apps open outbound connections (and in CI also keep fixed mock ports outside `net.ipv4.ip_local_port_range` or pass `--sysctl net.ipv4.ip_local_reserved_ports=<ports>`).
- Karate HTTP clients share a process-wide connection pool (`PooledHttpClientFactory`) across scenarios with isolated per-scenario cookies, timeouts and redirects; `karate.backupReportDir` defaults to `false`, and `karate.captureStepLogs` defaults to `false` when HTML, Cucumber JSON and JUnit XML reports are all disabled.
- Fixed mock and app ports are shared by everything in one network namespace. Run each parallel worker in its own container, or give each its own ports.
- Exit code is 0 only when all scenarios pass, no app crashed during the run, and `--write-timings` succeeded. A shard with no features prints `[engine] shard k/n has no features to run` and exits 0. Invalid `--threads`, shard and worker-database errors print `[engine:error]` and exit 1.
- On SIGTERM or SIGINT ato stops every started app's process tree and every mock within 20 seconds, then exits. Apps get a grace of at most 2 seconds then, whatever `stopGraceSeconds` says. ato records an app's child processes at each health check, so a child started after the last check can survive its parent.
- Relative paths in the config (`initSql`, `envFile`, `workingDir`) and in CLI flags (`--timings`, `--write-timings`, feature paths) resolve against the process working directory, not the config file or `karate.workingDir`. The runner image starts in `/app`, so pass `-w /work` or use absolute paths. Timings keys are relative to the same directory.
- Output directories get a suffix so parallel runs do not overwrite each other: `<outputDir>/shard-2-of-4`, `<outputDir>/worker-3`, `<outputDir>/shard-2-of-4-worker-3`.
- The CLI sets `io.netty.eventLoopThreads=2` unless already set, sizing the single shared daemon Netty worker group used by all mocks. Override with `JAVA_OPTS="-Dio.netty.eventLoopThreads=N"`. `-XX:ActiveProcessorCount=2` in `JAVA_OPTS` lowers JVM thread counts further, but it also limits the scheduler that runs parallel features, so it is opt-in.

## Commands

The commands below need the MySQL driver for `--worker` and `ato.db`. The shaded jar does not bundle it. Run them through the runner image (`docker run ... --config /work/ato.yml --worker 3 ...`), or use `java -cp api-test-orchestrator.jar:mysql-connector-j.jar io.vtz.apitest.interfaces.cli.ApiTestOrchestratorCli ...` in place of `java -jar api-test-orchestrator.jar ...`.

Plain run and log options (`--level` is DEBUG, INFO, WARN, ERROR or ALL; `--include` and `--exclude` take a regex and repeat):

```bash
java -jar api-test-orchestrator.jar --config ato.yml --level WARN --failed-only --no-color features/
```

Worker databases and cleanup (run each worker in its own container or network):

```bash
java -jar api-test-orchestrator.jar --config ato.yml --worker 3 features/
java -jar api-test-orchestrator.jar --config ato.yml --worker 3 --drop-worker-databases
```

Shard with timings (the shard takes feature files from positional paths or `karate.defaultPaths`; `classpath:` paths are refused):

```bash
java -jar api-test-orchestrator.jar --config ato.yml --shard 2/4 \
  --timings timings.json --write-timings timings-2.json --threads 4 features/
```

- Features are assigned longest first to the shard with the least total so far. A feature missing from `--timings` is weighted by file byte size (calibrated against known timings when present). Every runner computes the same split.
- `--timings` is a JSON object of path to seconds, relative to the working directory: `{"features/a.feature": 12.5}`. `--write-timings` safely merges feature durations using a file lock and atomic rename. Merge separate shard files with `jq -S -s add timings-*.json > timings.json`.

Dynamic work-stealing queue across parallel workers on a shared directory (`--queue-dir` cannot be combined with `--shard` or `classpath:` paths):

```bash
java -jar api-test-orchestrator.jar --config ato.yml \
  --worker 1 --queue-dir /shared/queue \
  --timings /shared/timings.json --write-timings /shared/timings.json features/
```

CI matrix:

```yaml
strategy:
  matrix:
    shard: [1, 2, 3, 4]
steps:
  - run: >
      java -jar api-test-orchestrator.jar --config ato.yml
      --shard ${{ matrix.shard }}/4
      --timings timings.json --write-timings timings-${{ matrix.shard }}.json
      features/
```

MySQL per worker: follow "One MySQL per Worker" in `README.md`. It starts a primary and a replica per Compose project (`-p ato-w<n>`) from `docker/per-worker-mysql/compose.yml`, with `ATO_INITDB_DIR` and `ATO_MYSQL_DATABASE` set, then `run --rm replica-setup`.

## Troubleshooting

| Symptom | Cause | Fix |
| --- | --- | --- |
| `mock server port N still in use after 70000ms` | the kernel gave the fixed port to an outbound connection as a local port, and holds it about 60 seconds | add the port to `karate.mockPorts` so ato reserves it before apps/DB start, keep fixed mock ports out of `net.ipv4.ip_local_port_range`, or pass `--sysctl net.ipv4.ip_local_reserved_ports=<ports>` |
| `NoHttpResponseException` when a mock restarts on the same port | `karate.mockKeepAlive: true` makes the client reuse a pooled connection to the stopped listener | remove `mockKeepAlive` (default false) |
| `Another process is using <name>_w<n>` | that worker number is held by a running process | use a different `--worker`, or wait for the other process to end |
| Config seems ignored, `[engine:warn] --config ... overrides preset` | `ATO_CONFIG` or `-Dato.config` points to a different file; `--config` wins | remove the preset or pass the file you intend |
| Features see defaults and no database | Karate started without this CLI and without `ato.config` or `ATO_CONFIG` | set one of them |
| `Missing config variable: X` | `${X}` in the config is not an environment variable or system property | export it |
| `Database is not configured: <name>` | no `database.targets.<name>.jdbcUrl` | add the target or fix the name |
| Run fails before Karate with `[<app>] ...` and last output lines | app exited, or health check never answered below 500 within `healthTimeout` | check `command`, port in `baseUrl` matches the app's port, `healthPath`, raise `healthTimeout` |
| `app '<name>' exited with code N during the run` and exit 1 | app crashed mid-run | read its `[<name>]` output above the line |
| `app '<name>' has no dbEnv` | `--worker` with an app that does not map its database keys | add `dbEnv` for every key that holds a database name |
| Two workers still collide on data | a key not in `dbEnv`, a hardcoded JDBC URL in a feature, or server-wide SQL | map the key, use `ato.db(...)`, or switch to MySQL per worker |
| `--shard needs feature files on disk, but got classpath:...` | classpath paths cannot be listed | pass file or directory paths |
| Many threads with many mocks | high `io.netty.eventLoopThreads` override | keep the default shared-group cap of 2 or tune `-Dio.netty.eventLoopThreads` in `JAVA_OPTS` |
