# Optimizing CI, Config, and Karate Suites for `api-test-orchestrator`

Use this guide when migrating an existing test repository to newer `api-test-orchestrator` (`ato`) releases or optimizing slow, flaky Karate suites on low-CPU CI runners (for example, 2-vCPU runners).

Apply changes in order of ROI and safety. Verify the suite after each phase before moving to the next.

---

## 1. Config (`api-test-orchestrator.yml`)

### Replace legacy `api:` shell wrappers with `apps:`
If `api.command` invokes a wrapper script that starts multiple processes and polls them with `curl` + `sleep`, migrate to `apps:` with `dependsOn`:

```yaml
apps:
  billing:
    command: [/go/bin/billing]
    baseUrl: http://localhost:8082
    healthPath: /health
    healthIntervalMillis: 250
  orders:
    command: [/go/bin/orders]
    baseUrl: http://localhost:8081
    healthPath: /health
    healthIntervalMillis: 250
    dependsOn: [billing]
```

- Independent apps start in parallel on virtual threads.
- Health probing uses progressive backoff (`25ms -> 50ms -> 100ms -> 200ms -> healthIntervalMillis`), cutting 0.5–1.0s of dead wait per fast-starting service compared to fixed 1s shell loops.
- Mid-run crashes of any dependency app are detected and reported automatically.

### Pre-reserve fixed mock ports before apps or DB pools start
On Linux, the default ephemeral port range is `32768–60999`. Fixed mock ports inside that range (for example `39990–39994`) can be claimed as outbound source ports by MySQL pools or app startup traffic before the first mock starts, causing `mock server port N still in use after 70000ms`.

Configure `karate.mockPorts` so `ato` binds non-listening `SO_REUSEADDR` placeholders before preparing databases or starting apps:

```yaml
karate:
  mockPorts: [39990, 39991, 39992, 39993, 39994, 3000]
```

In Docker CI, also pass `--sysctl net.ipv4.ip_local_reserved_ports=39990-39994` (or move fixed mock ports outside `32768–60999`) for belt-and-suspenders kernel protection.

### Disable unused reports and step-log capture in CI
Every enabled report format forces Karate to retain call results and capture/pretty-print HTTP request and response bodies in memory. `outputJsonLines: true` flushes every run event synchronously to disk.

Recommended CI defaults:

```yaml
karate:
  outputDir: /tmp/report
  outputHtml: false
  outputJsonLines: false
  outputCucumberJson: false
  outputJunitXml: false
  backupReportDir: false
  consoleLevel: warn
```

- Leave `captureStepLogs` unset (auto): `ato` automatically turns step-log capture off when HTML, Cucumber JSON, and JUnit XML reports are all `false`, and sets `retainCallResults(false)` and `retainStepLogs(false)`.
- Only set `outputHtml: true` or `outputJsonLines: true` on jobs that actually upload and inspect those artifacts.

### Keep log processing light on 2-vCPU runners

```yaml
logging:
  level: WARN
  colors: false
  failedOnly: true
  sqlStats: false
  excludePatterns:
    - health
```

- Avoid `logging.level: ALL` in routine CI runs; use `INFO` or `WARN` unless debugging a failure.
- Prefer plain literal substrings in `includePatterns` / `excludePatterns` (such as `health`) instead of complex regular expressions; `ato` routes plain literals through a zero-regex substring fast path.
- Pass `--no-color` in CI.
- Enable `sqlStats: true` only when profiling SQL counts.

---

## 2. Mock Servers & Bind-Failure Prevention

### Remove legacy `startMockServer` JS retry workarounds
Older suites often wrapped `startMockServer` in a JS `try/catch` + `stopMockServer` + `Thread.sleep` retry loop to work around `BindException: Address already in use`. Remove that wrapper once upgraded:
- `ato` hosts mocks on a shared Netty `EventLoopGroup` with explicit `SO_REUSEADDR`, zero 100ms Netty quiet period, IPv4 + IPv6 listener probing, TCP self-connect protection (`SO_LINGER 0`), placeholder port reservations, and bounded leak-free bind retries.
- JS-side catch-and-stop retry loops hide real conflicts and add avoidable sleeps.

### Prefer hot-swap or `setVariable` over teardown/restart churn
- Keep `karate.mockKeepAlive: false` and `karate.mockStopMode: fast` (the defaults). `ato` sends `Connection: close` on all non-1xx responses (including 404, 500, CORS preflights, and `karate.proceed()`) and handles `Expect: 100-continue` cleanly.
- Starting a fixed-port mock when the same port already runs a mock with the same TLS and `keepAlive` settings **hot-swaps the `MockHandler` in place** (~0.3ms, zero socket close/re-bind, zero `TIME_WAIT`).
  - Do not call `stopMockServer(port)` in `afterScenario` unless the test specifically needs the port closed (`ECONNREFUSED`) afterward.
  - For stateless mocks used across every scenario in a feature, start once with `callonce` and stop in `afterFeature` (or let the next feature supersede/hot-swap it).
  - To vary a mock response within a scenario, mutate state on the live mock with `ato.mocks().setVariable(port, key, value)` instead of restarting the mock.
- Never call `stopAllMockServers()` if the suite runs a process-wide `callSingle` mock or uses `threads > 1`. Stop specific mocks by `id` (`ato.mocks().stop(server.id())`) or port.
- When using `ssl: true`, pass explicit `certPath`/`keyPath` (cached by path, mtime, and size). Avoid regenerating certificates inside test scenarios.

---

## 3. `karate-config.js` & Feature Hot Paths

### Load `ato` once per JVM
Keep `karate-config.js` thin with zero DB writes or process spawns. Load `ApiTestOrchestrator.fromEnvironment()` through `karate.callSingle` so every scenario shares the same facade instance:

```javascript
function fn() {
  const ato = karate.callSingle("classpath:init-ato.js");
  return { ato: ato };
}
```

(`ato` also caches parsed config snapshots and shares JDBC pools and pooled HTTP connections process-wide, so `fromEnvironment()` is safe and fast either way, but `callSingle` still minimizes per-scenario JS work.)

### Eliminate the 300 ms MySQL `syncReplica()` / `MASTER_POS_WAIT` stall
When a suite runs against a real MySQL 8.0/8.4 primary + replica and uses `MASTER_POS_WAIT()` / `SOURCE_POS_WAIT()` (e.g., via a `syncReplica()` barrier before HTTP requests or batch jobs), each call can stall **~300 ms** even on `tmpfs` with `sync_binlog=0`.

This is **not** real replication lag: MySQL 8.0+ defaults to `replica_parallel_workers = 4` and `replica_checkpoint_period = 300` (ms). With parallel applier workers enabled, `MASTER_POS_WAIT` / `SOURCE_POS_WAIT` waits for the coordinator's checkpointed position to advance, which only ticks every 300 ms even though the replica applied the binlog event in < 1 ms.

Fix the replica config first (keeps 100% real asynchronous replication and preserves every test assertion without changing `karate-config.js`):

```ini
# In the test replica's my.cnf (or pass --replica-checkpoint-period=1 to mysqld)
replica_checkpoint_period = 1
```

(`replica_checkpoint_period = 1` works cleanly on both MySQL 8.0 and 8.4; `replica_parallel_workers = 0` also removes the checkpoint timer on MySQL 8.0.)

Be careful before removing or gating a `karate.configure("headers", () => { syncReplica(); return {}; })` hook:
- **Intra-request replica lag** (an endpoint writes to primary and reads from replica inside the same HTTP request) is still detected either way, because the hook only runs *between* HTTP requests.
- **Cross-request setup writes** (`POST` in Request 1 followed by `GET` in Request 2): if you gate `syncReplica()` only on Karate's DB helpers (`insertSafe`, `insertRows`, `dbUpdate`, `truncateTable`, `truncateTables`), Request 2 will no longer wait for Request 1's write to replicate and may flake unless write HTTP methods also trigger a sync (or the test calls `syncReplica()` explicitly).
- **Intentional cross-request eventual-consistency tests**: tests specifically asserting stale-replica behavior across two HTTP requests should disable or skip the barrier rather than running `syncReplica()` between them.
- Once `replica_checkpoint_period = 1` is set, each `syncReplica()` call drops from ~300 ms to ~1 ms, so keeping the barrier is cheap while avoiding cross-request test flakes.

### Batch DB fixture inserts and table truncations
Replace loops of single-row `insertSafe(...)` and sequential `truncateTable(...)` calls with the batch facade methods:

```gherkin
* eval ato.db().truncateTables(['order_items', 'orders', 'invoices'])
* def inserted = ato.db().insertRows('order_items', [
    { order_id: 1, sku: 'A-1', qty: 2 },
    { order_id: 1, sku: 'B-2', qty: 1 }
  ])
```

- `insertRows` borrows one connection and executes a JDBC batch (with MySQL `rewriteBatchedStatements=true`, consecutive rows with matching columns collapse into a single multi-row `INSERT`).
- `truncateTables` borrows one connection and batches all `TRUNCATE TABLE` statements together.
- Flat bridge equivalents on `ato.helpers()`: `insertRows([db,] table, rows[, ignoreKeys])` and `truncateTables([db,] tables)`.

### Remove fixed `Thread.sleep(...)` waits
Replace blind sleeps in features and batch helpers with bounded polling (`retry until` in Karate, or waiting on a DB row / HTTP status / mock variable). Fixed 1s sleeps accumulate rapidly across hundreds of scenarios on serialized shards.

### Keep HTTP keep-alive reuse effective
`ato` shares a pooled HTTP connection manager across scenarios (with per-scenario isolated cookies, timeouts, and redirect config, and lazy TLS initialization so HTTP-only suites skip loading system CA truststores). Avoid unnecessarily overriding `proxy`, `localAddress`, `httpRetryEnabled`, or custom `trustStore` on scenarios that do not need them, as those fall back to a dedicated per-scenario `ApacheHttpClient`.

### Avoid `call read('helper.feature')` inside every scenario
Karate reparses feature files on each `call read(...)`. For shared setup or auth helpers, use `callonce` (which `ato` automatically evicts from `callOnceCacheStore` / `setupOnceCacheStore` on top-level feature exit so fixtures do not accumulate in Old Gen) or `karate.callSingle` / JS functions in `karate-config.js`.

---

## 4. Sharding, Parallelism & CI Pipeline

### Use built-in `--shard` + `--timings`
Replace custom sharding scripts with `ato`'s native sharding:

```bash
api-test-orchestrator \
  --config /app/api-test-orchestrator.yml \
  --shard "${SHARD_INDEX}/${SHARD_TOTAL}" \
  --timings /work/feature-timings.json \
  --write-timings "/work/timings-${SHARD_INDEX}.json" \
  /tests
```

- Features are scheduled longest-first onto the lightest shard.
- Features missing from `--timings` are automatically weighted by file byte size (calibrated against known timings when present), preventing skewed shards on cold starts or newly added features.
- Merge shard timings periodically with `jq -S -s add timings-*.json > feature-timings.json`.

### Use dynamic work-stealing (`--queue-dir`) for multi-worker hosts
When running multiple worker containers on the same host (or any runners sharing a mounted volume), prefer `--queue-dir <dir>` over static `--shard k/n` to eliminate idle tails caused by timing drift or cold estimates:

```bash
# Launch N workers in parallel (each with its own container network and --worker <n>)
api-test-orchestrator \
  --config /app/api-test-orchestrator.yml \
  --worker "${WORKER_ID}" \
  --queue-dir /shared/queue \
  --timings /shared/feature-timings.json \
  --write-timings /shared/feature-timings.json \
  /tests
```

- The first worker initializes `<queue-dir>` under an exclusive file lock with zero-padded `.todo` entries sorted longest-first (using `--timings` with file-size fallback).
- Each worker starts apps and worker databases once, reuses one `PooledHttpClientFactory` and `callSingle` cache across claimed features, claims the next `.todo` atomically via `ATOMIC_MOVE`, and discards each feature's `Suite` immediately on completion (keeping heap usage O(1) per feature).
- `--write-timings` uses a file lock + atomic move, so multiple `--queue-dir` workers can safely merge into the same timings file.
- `--queue-dir` cannot be combined with `--shard` or `classpath:` paths.

### Choose the right concurrency model

| Strategy | When to use | Mock & DB requirements |
| --- | --- | --- |
| **Dynamic queue workers (`--queue-dir` + `--worker n`)** | Fastest option on a multi-core runner (4–8+ vCPU) or shared volume: eliminates shard tail imbalance and keeps per-worker memory O(1) | Shared filesystem mount for `--queue-dir`; apps take DB names via `dbEnv` (or per-worker MySQL); separate container network namespaces if mocks use fixed ports |
| **More CI shards (`--shard k/n`)** | Fastest drop-in win across independent CI VMs with no shared volume, or suites with server-wide MySQL state (`MASTER_POS_WAIT`, `SET GLOBAL`, `performance_schema`) | None — each shard has its own network namespace and MySQL stack |
| **Parallel worker containers (`--worker n`)** | Static shards against one shared MySQL on a larger runner (independent logical DBs provision in parallel using a single lock connection) | Apps must take DB names via `dbEnv`; features must use `ato.db(...)`; no server-wide MySQL state; separate container network namespaces if mocks use fixed ports |
| **Per-worker MySQL (`docker/per-worker-mysql`)** | Parallel workers on one host when suites need isolated replicas or server-wide SQL (combines cleanly with `--queue-dir`) | Run each worker container on its worker Compose network without `--worker` |
| **In-JVM threads (`--threads n`)** | Features with independent data and dynamic mock ports (`port: 0`); `ato` automatically orders features longest-first when `threads > 1` | Never use `@parallel=false` (ignored in Karate v2); guard shared fixed mock ports or shared DB tables with `@lock=<name>` (e.g. `@lock=port-39992`), stop mocks by `id`, never call `stopAllMockServers()` |

### Tune JVM & container startup in CI
- The Corretto 27 runner image automatically applies low-memory / fast-CI JVM defaults unless overridden in `JAVA_OPTS`:
  - `-XX:+UseCompactObjectHeaders`
  - `-XX:+UseSerialGC -XX:MinHeapFreeRatio=10 -XX:MaxHeapFreeRatio=20 -XX:MaxRAMPercentage=15 -XX:MaxNewSize=64m`
  - `-XX:MetaspaceSize=48m -Xss384k`
  - `-XX:TieredStopAtLevel=1` when effective cgroup CPUs `<= 2` (detected from cgroup v2 `cpu.max` / cgroup v1 quota / `nproc`)
- Every default is skipped automatically if you pass an overriding flag in `JAVA_OPTS` (for example `-XX:+UseG1GC`, `-Xmx1g`, `-XX:+TieredCompilation`, or `-Xss512k`).
- Keep these defaults on 2-vCPU CI runners; they typically cut Peak RSS by 40–50% while lowering startup and JIT contention. If a single worker runs very high `--threads` on a large-RAM runner (8+ vCPU), override with `JAVA_OPTS="-XX:+UseG1GC -Xmx2g"`.
- Speed up MySQL service cold boot and replication in CI:
  - Mount MySQL datadir on `tmpfs` with `--innodb-flush-log-at-trx-commit=0 --skip-log-bin` (except when replication is required, where `--sync-binlog=0 --innodb-flush-log-at-trx-commit=0` keeps binlogs fast, and `--replica-checkpoint-period=1` on the replica eliminates the default 300 ms `MASTER_POS_WAIT` / `SOURCE_POS_WAIT` checkpoint stall).
  - Use `1s–2s` healthcheck intervals instead of `5s` during container boot.
  - Avoid importing the same large seed SQL twice into separate containers when a pre-initialized image or single dump restore can replace multi-file `initdb` replay.
  - Mount a persistent/cached mock TLS cert if `ATO_MOCK_SSL_GENERATE=true` runs on every shard; `ato`'s entrypoint skips `update-ca-trust extract` when the anchor cert hash is unchanged.

---

## 5. Step-by-Step Migration Checklist for Agents

Execute in this order and verify green tests + measure wall-clock time after each step:

1. **Upgrade `ato` image/jar** to the latest Java 27 release.
2. **Harden config**: add `karate.mockPorts`, disable unused reports (`outputHtml`, `outputJsonLines`, `outputCucumberJson`, `outputJunitXml`, `backupReportDir`), set `logging.level: WARN` (or `INFO`) + `failedOnly: true` + literal `excludePatterns`, and migrate `api:` wrapper scripts to `apps:`.
3. **Clean up mock usage**: remove JS `startMockServer` retry/sleep loops; remove redundant `afterScenario` `stopMockServer` calls where the next scenario reuses the same fixed port; switch response variations to `setVariable` where practical.
4. **Optimize DB & sync hot paths**: set `replica_checkpoint_period = 1` on test MySQL replicas to eliminate the 300 ms `MASTER_POS_WAIT` / `SOURCE_POS_WAIT` stall (keeping replica-lag semantics intact); convert multi-row fixture loops and multi-table cleanups to `insertRows` / `truncateTables`; replace fixed `Thread.sleep` calls with polling assertions.
5. **Optimize CI sharding & concurrency**: switch to built-in `--shard` / `--timings` / `--write-timings`; tune shard count (or `--worker` / `--threads` with `@lock=` and dynamic ports); benchmark `JAVA_OPTS` and MySQL `tmpfs`/boot settings on the target CI runner.
