# API Test Orchestrator

Java-based orchestration framework for API scenario test suites.

This project is intentionally generic. It currently uses Karate v2 as an
embedded engine, but the project name, Java package, CLI, and facade are not
named after that engine.

It replaces process-wrapper style monitoring with a library-first design:

- Karate is executed through `io.karatelabs.core.Runner`.
- Mock servers are started through `io.karatelabs.core.MockServer`.
- Database fixture access and row preparation live behind generic Java services
  instead of large `karate-config.js` scripts.
- API process logs are parsed, filtered, correlated, and summarized by Java.
- Feature files call a small facade exposed by a thin `karate-config.js`.

## Thin `karate-config.js`

```javascript
function fn() {
  const Framework = Java.type("io.vtz.apitest.interfaces.facade.ApiTestOrchestrator");
  return { ato: Framework.fromEnvironment() };
}
```

Karate evaluates `karate-config.js` once per scenario, so this constructs an
orchestrator per scenario. That is fine: database connection pools are shared
per target for the life of the process, so no connections leak as the suite grows.

Then features can call Java-backed helpers:

```gherkin
* def inserted = ato.db().insertSafe('cases', { business_date: ato.date().sqlDate(2025, 10, 1) })
* def auditRows = ato.db('audit').query('select * from audit_events')
* def fixtureKey = ato.ids().randomString()
* def sqs = ato.mocks().start({ feature: 'classpath:aws/sqs-success.feature', port: 39992, ssl: true })
* match ato.checksum().md5('{"batchID":2}') == 'c59b879de192eae4320a260a504ce0be'
* assert ato.helpers().isBefore('2025-10-01', '2025-10-31')
* def batch = ato.helpers().execCmd({ args: ['/go/bin/batch'], envFile: '/app/.env', env: { BATCH_ID: '2' } })
* match batch.exitCode() == 0
* ato.mocks().stopAll()
```

`execCmd` runs the supplied argument list without a shell wrapper. `envFile`
loads dotenv-style defaults without overwriting the parent process environment,
and `env` entries are explicit overrides. Command output is streamed through the
same JSON log formatter as API logs with a `[batch]` prefix unless `logPrefix`
is supplied. Child stdin is closed by default, and `timeoutSeconds` defaults to
600 seconds so a stuck batch command cannot block the scenario indefinitely.

A compatibility bridge is also available when an existing suite already has
global helper names:

```javascript
function fn() {
  const Framework = Java.type("io.vtz.apitest.interfaces.facade.ApiTestOrchestrator");
  const ato = Framework.fromEnvironment();
  const helpers = ato.helpers();
  return {
    ato,
    dbQuery: (sql) => helpers.dbQuery(sql),
    auditQuery: (sql) => helpers.dbQuery("audit", sql),
    insertSafe: (table, row, ignore = []) => helpers.insertSafe(table, row, ignore),
    sqlDate: (y, m, d) => helpers.sqlDate(y, m, d),
    startMockServer: (config) => helpers.startMockServer(config)
  };
}
```

## Where Feature Config Comes From

`ApiTestOrchestrator.fromEnvironment()` reads the config file named by the
`ato.config` system property, then by the `ATO_CONFIG` environment variable.
With neither it uses defaults, plus a database target when `ATO_JDBC_URL` is set.

The CLI sets `ato.config` to the absolute path given with `--config` before it
starts Karate, so features read the same file as the CLI: `karate.*`,
`database.*` and every other key. An explicit `--config` wins over a different
`-Dato.config` or `ATO_CONFIG`, and the CLI then prints one `[engine:warn]` line
on stderr naming both paths. If your code starts Karate without this CLI, set
`ato.config` or `ATO_CONFIG` yourself.

## `@parallel=false` Is Ignored

Karate v2 ignores `@parallel=false` and uses `@lock=<name>` instead. Karate logs
its own warning for the tag. So that every occurrence is listed with its place,
the CLI also scans the feature files it passes to Karate before the run and prints
`[engine:warn] <file>:<line> @parallel=false is ignored by Karate v2, use @lock=<name> instead`
on stderr for each occurrence on a tag line. The warning does not fail the run.

The scan covers positional paths, or `karate.defaultPaths` when none are given.
It reads files and walks directories recursively, resolves relative paths
against the JVM working directory as Karate does, and skips `classpath:` paths. Comments, step text
and doc strings are not reported.

## Running Several Apps

`apps` starts one process per entry, so a scenario can call app A, then app B,
then check database rows. The legacy `api` key still works and behaves as one
app named `api`. Setting both `api` and `apps.api` is an error.

```yaml
apps:
  orders:
    command: [/opt/orders/server]
    envFile: /opt/orders/.env
    environment: { PORT: "8081" }
    dbEnv: { ORDERS_DB_NAME: orders }
    baseUrl: http://localhost:8081
    healthPath: /health
  billing:
    command: [/opt/billing/server]
    environment: { PORT: "8082" }
    baseUrl: http://localhost:8082
    dependsOn: [orders]
```

```gherkin
* url ato.apps().url('orders')
```

- `command` and `baseUrl` are required. `workingDir`, `healthPath` (default `/`),
  `healthTimeout` (seconds, 30), `healthIntervalMillis` (250) and `stopGraceSeconds`
  (5) are optional. Names in `dependsOn` must exist, and cycles are rejected.
- Environment, lowest to highest precedence: the inherited environment, `envFile`,
  `environment`, `dbEnv`. Nothing overrides `dbEnv`. This is the reverse of
  `execCmd`, where the parent environment wins. `dbEnv` maps an environment key to
  a database name and is written as given for now.
- An app starts when every app in its `dependsOn` is healthy, and apps with no
  pending dependency start in parallel. Stop runs in reverse order, in parallel
  within a level. ato sends SIGTERM to the whole process tree, then SIGKILL to what
  is left after `stopGraceSeconds`. ato records an app's child processes at each
  health check. A child started after the last check, or by an app whose main process
  exits within milliseconds of starting, keeps running when that process exits first.
- Healthy means `GET baseUrl + healthPath` answers with a status below 500, so a
  404 is healthy and a 503 is not. A refused connection is retried until
  `healthTimeout`. The legacy `api` key keeps its TCP check on `healthUrl`.
- An app that exits before it is healthy fails the run with its name, exit code
  and last output lines, before Karate starts. An app that exits during the run
  prints one `[engine:error]` line and makes the exit code non-zero. The run is
  not interrupted.
- Output lines carry the prefix `[<name>] `. `--no-api` starts none of the apps.

## Restarting a Mock on the Same Port

Mocks send `Connection: close` by default, so a scenario can stop a fixed-port
mock, start it again on the same port and call it with the same HTTP client.
`karate.mockStopMode` (`fast` or `wait`) and `karate.mockKeepAlive` change this.
[docs/mock-servers.md](docs/mock-servers.md) has the details: response headers,
stop modes, and the port placeholder ato keeps on Linux.

## Project-Specific Rules

Keep private backend rules in the consuming project, not in this public core.
For table-specific defaults, either provide config:

```yaml
database:
  defaults:
    tenant_id: 7
  tableDefaults:
    cases:
      status: OPEN
  generatedColumns:
    fixture_key:
      tables: [cases]
      length: 16
```

Multiple named databases are supported. `defaultName` is used by `ato.db()`,
`ato.helpers().dbQuery(sql)`, and other default helper calls. Additional targets
are accessed with `ato.db("name")` or named bridge methods.

```yaml
database:
  defaultName: primary
  targets:
    primary:
      jdbcUrl: jdbc:mysql://mysql:3306/app_db
      username: app
      password: secret
      defaults:
        tenant_id: 7
    audit:
      jdbcUrl: jdbc:mysql://mysql:3306/audit_db
      username: audit
      password: secret
      tableDefaults:
        events:
          source: feature
```

or publish a private wrapper/extension in that backend repo that returns the
same generic config object. This keeps domain names, business defaults, and
fixture conventions out of the reusable orchestrator.

## CLI

```bash
mvn -q -DskipTests package
java -jar target/api-test-orchestrator-0.1.0-SNAPSHOT.jar \
  --config examples/api-test-orchestrator.yml \
  /tests/create_case.feature
```

## JVM Thread Footprint

The CLI sets `io.netty.eventLoopThreads` to `2` before Karate loads Netty, unless
the property is already set. Karate gives every mock its own Netty worker group,
sized at twice the processor count by default, so on a 10-core host each live mock
can hold 20 worker threads.

Override it with `JAVA_OPTS`, which the runner image entrypoint passes to `java`:
`JAVA_OPTS="-Dio.netty.eventLoopThreads=N"`. A `-D` on the `java` command line or
in `JAVA_TOOL_OPTIONS` also wins. If your code starts Karate without this CLI,
ato does not set the property, so set it yourself before Karate starts.

Measured in the runner image on a 10-core host (median of 3 runs; 4 parallel
features, 40 mocks, 8 requests per mock, 100 ms response delay):

| Setting | Peak threads | Median threads | Netty workers at peak | Wall time |
| --- | --- | --- | --- | --- |
| Netty default (2 x cores) | 131 | 74 | 80 | 11.14 s |
| ato default (`2`) | 76 | 57.5 | 24 | 11.21 s |
| ato default plus `-XX:ActiveProcessorCount=2` | 50 | 43 | 16 | 11.15 s |

The wall time differences (at most 0.07 s) are inside the spread (0.16 s). The
suite waits on the delayed responses and the JVM used 0.56 to 0.70 of one core.

`-XX:ActiveProcessorCount=2` in `JAVA_OPTS` is optional. It lowers every thread
count the JVM sizes from the processor count, including the virtual-thread
scheduler (11 carrier threads at peak, 3 with the option). The CLI does not set
it, because it changes `Runtime.availableProcessors()` for the whole JVM and so
limits the scheduler that runs parallel Karate features. Without
response delay (320 mocks, 30 requests each, `karate.threads: 4`) the JVM used 5.8
cores on average, 3.8 with the option, and the wall time went from 6.93 s to 7.30 s
(median of 3 runs).

## API JSON Log Colors

API stdout lines that parse as JSON can be colorized by log level. Configure the
fallback level palette under `logging.jsonLogColors`, per-log-type base colors
under `logging.jsonLogTypeColors`, and key/value highlights under
`logging.jsonLogHighlightColors`; non-JSON API lines remain uncolored.

```yaml
logging:
  colors: true
  jsonLogColors:
    DEBUG: cyan
    INFO: green
    WARN: yellow
    ERROR: red
  jsonLogTypeColors:
    apiError: red
    apiSql: bright-blue
    apiBodyDump: green
    apiRequest: bright-white dimmed
    apiGeneral: bright-white dimmed
  jsonLogHighlightColors:
    sql: bright-yellow
    rowsAffected: bright-green bold
    statusOk: green
    statusError: red bold
```

Supported colors are `black`, `red`, `green`, `yellow`, `blue`, `magenta`,
`cyan`, `white`, and their `bright-*` variants. Add `bold` or `dimmed` to a
color value to apply extra styling. Pass `--no-color` to the CLI to disable ANSI
color output for CI logs.

## Releases

GitHub Actions builds release JARs and a reusable Docker runner image from
version tags. To publish a release, create and push a tag whose name starts with
`v`:

```bash
git tag v0.1.0
git push origin v0.1.0
```

The release workflow derives Maven version `0.1.0` from tag `v0.1.0`, runs the
test suite, builds the shaded JAR, verifies that MySQL Connector/J and
`protobuf-java` are not bundled, and publishes these GitHub Release assets:

- `api-test-orchestrator-v0.1.0.jar`
- `api-test-orchestrator-v0.1.0.jar.sha256`

The same workflow also publishes a multi-arch runner image to GHCR:

```text
ghcr.io/nrngnl/api-test-orchestrator:v0.1.0
ghcr.io/nrngnl/api-test-orchestrator:0.1.0
ghcr.io/nrngnl/api-test-orchestrator:latest
```

The image contains the shaded JAR, MySQL Connector/J, and the runtime
entrypoint. Mock HTTPS certificates can be generated and trusted at container
startup with environment variables:

```bash
docker run --rm \
  -e ATO_MOCK_SSL_GENERATE=true \
  -e ATO_MOCK_SSL_CERT_PATH=/app/mock.crt \
  -e ATO_MOCK_SSL_KEY_PATH=/app/mock.key \
  -e ATO_TRUST_MOCK_SSL_CERT=true \
  ghcr.io/nrngnl/api-test-orchestrator:v0.1.0 --help
```

If release creation fails with a permissions error, enable read/write workflow
permissions for GitHub Actions in the repository settings.

## Scheduled Dependency PRs

`.github/workflows/dependency-update.yml` runs weekly and can also be started
manually with `workflow_dispatch`. It checks Maven Central for newer releases of
`io.karatelabs:karate-core` and `com.mysql:mysql-connector-j`, updates
`karate.version` and `mysql.connector.version` in `pom.xml`, syncs the runner
Dockerfile's JDBC version default, runs Maven tests plus a package build, and
opens or updates `automation/update-runtime-dependencies`. The PR body includes
the validation results, and the workflow fails after PR creation if validation
does not pass.

The workflow works with the default `GITHUB_TOKEN`, but GitHub may require a
maintainer to approve PR checks from that token. To have PR checks run
automatically, configure one of these secret sets:

- GitHub App, recommended for automation:
  - `DEPENDENCY_UPDATE_APP_ID`
  - `DEPENDENCY_UPDATE_APP_PRIVATE_KEY`
- Fine-grained PAT:
  - `DEPENDENCY_UPDATE_TOKEN`

The token or app needs repository permissions for Contents read/write and Pull
requests read/write on this repository.

## License and JDBC Drivers

Copyright 2026 API Test Orchestrator contributors.

The project source is licensed under Apache License 2.0. The shaded executable
JAR bundles third-party libraries under their own licenses; see `NOTICE` and
`THIRD-PARTY.txt` for the bundled dependency notices.

MySQL Connector/J is intentionally not bundled into the shaded JAR. Oracle
licenses Connector/J under GPLv2 with the Universal FOSS Exception, so keeping
it as a runtime-provided driver avoids presenting the executable JAR as if every
bundled component were Apache-2.0.

The Docker runner image provides MySQL Connector/J as a runtime library under
`/app/lib` instead of bundling it into the shaded JAR.

For MySQL-backed tests, download or resolve the driver in the consuming project
and put it on the runtime classpath:

```bash
mvn dependency:copy \
  -Dartifact=com.mysql:mysql-connector-j:9.7.0 \
  -DoutputDirectory=target/drivers

java -cp "target/api-test-orchestrator-0.1.0-SNAPSHOT.jar:target/drivers/mysql-connector-j-9.7.0.jar" \
  io.vtz.apitest.interfaces.cli.ApiTestOrchestratorCli \
  --config examples/api-test-orchestrator.yml \
  /tests/create_case.feature
```

When distributing a package that includes extra JDBC drivers, include those
drivers' license files and notices alongside your distribution. If you do not
use MySQL, no MySQL driver is needed.

## Architecture

```text
src/main/java/io/vtz/apitest/
├── domain/          # Test, mock, DB, process, and log concepts
├── application/     # Use cases and ports
├── infrastructure/  # Karate, JDBC, process, config, and logging adapters
└── interfaces/      # CLI plus facade exposed to Karate feature files
```

The core rule is simple: Karate feature files describe scenarios; Java owns
orchestration, resources, database access, checksums, log filtering, and v2
runtime details.
