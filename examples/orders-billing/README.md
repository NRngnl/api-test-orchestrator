# Orders and Billing Example

A runnable suite for two small HTTP apps, one MySQL and one mock. Copy this
directory to start a suite of your own.

```text
Karate scenario -> orders :8081 -> billing :8082 -> payment provider mock :9090
                   orders db       billing db       (started by the scenario)
```

- `orders` stores an order in the `orders` database and asks `billing` for an invoice.
- `billing` asks the payment provider to charge, then stores the invoice in the
  `billing` database. Amounts above 1000 are declined.
- `apps/` holds both apps as plain Java source files. The runner image already has a
  JRE and the MySQL driver, so `java -cp '/app/lib/*' apps/Orders.java` needs no build. Launching a program from several source files needs Java 22 or later; the runner image has Java 27.
  Requests use query parameters to avoid a JSON library.

## What it shows

| Feature | Shows |
| --- | --- |
| `features/create-order.feature` | one scenario across both apps, then rows checked in both databases with `ato.db('orders')` and `ato.db('billing')` |
| `features/payment-declined.feature` | a mock started by the scenario (`mocks/payment-provider.feature`) deciding what billing stores |
| `features/invoice-fixture.feature` | a row inserted with `ato.db('billing').insertSafe(...)`, then read through the API |

`api-test-orchestrator.yml` uses `apps` with `dependsOn` (orders waits for billing),
`dbEnv` for the database names the apps read, `database.targets` for the features,
and `mysql` plus `databases` for `--worker`.

## Run it

Needs Docker with Compose. One command builds the runner image `ato-runner:example`
from this checkout when it is missing, starts MySQL, runs the suite and removes
the containers:

```bash
examples/orders-billing/run.sh
```

Expected output ends with:

```text
features:    3 | passed:    3 | all passed
scenarios:   3 | passed:    3 | all passed
[engine] features=3 failed=0 scenarios=3 failed=0 duration=... report=/tmp/report
```

`run.sh build` rebuilds the image after you change the Java sources of ato.

## Run two workers in parallel

```bash
examples/orders-billing/run.sh workers
```

This starts one MySQL and two suite containers, with `--worker 1` and `--worker 2`.
Each container prints its lines with a `[worker n]` prefix. ato copies the databases
to `orders_w1`, `billing_w1`, `orders_w2` and `billing_w2`, and passes those names to
the apps through `dbEnv`. Both workers insert the fixed invoice `9001` and see the
same order id, and neither disturbs the other.

This uses the shared-instance `--worker` mode, not `docker/per-worker-mysql`. It
needs one MySQL and one flag, and it covers a suite with several databases. Use
`docker/per-worker-mysql` when the suite needs a real replica or server-wide state
(see [One MySQL per Worker](../../README.md#one-mysql-per-worker)). Each worker is its
own container, so every worker reuses ports 8081, 8082 and 9090.

## Adapt it

- Replace `apps/` with your own commands under `apps.<name>.command`, and set
  `baseUrl`, `healthPath` and `dependsOn`.
- Map every environment key that holds a database name in `dbEnv`, or workers
  share that database.
- Keep schema files free of `USE` and `CREATE DATABASE`, and do not name a table
  like a logical database (a table `orders` in database `orders` is refused with
  `--worker`). `db/init.sql` only creates the databases for the plain run.
- Mock ports are fixed here, so keep `karate.threads: 1`, or give each parallel
  scenario its own port.
- `compose.yml` pins MySQL by digest and keeps the data in tmpfs. The `root`
  password is for a throwaway container only.
