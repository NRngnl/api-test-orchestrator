# Mock Servers

## Restarting a Mock on the Same Port

Mocks send `Connection: close` on every response a mock scenario produces,
added to the feature's own `configure responseHeaders` and scenario
`responseHeaders`. A `Connection` header set by the feature is kept. These
responses do not carry it: the 404 for a request that matches no scenario,
responses passed through with `karate.proceed()`, CORS preflight responses, and
500 responses for a failed mock scenario. Otherwise a client holds
no pooled connection to a stopped mock, so a scenario can stop a fixed-port mock,
start it again on the same port and call it with the same HTTP client.

With this default, a request from Karate's own HTTP client to a mock logs one
`ERROR ... HttpServerHandler - http server pipeline error: java.net.SocketException: Connection reset`
line after the response. The response is not affected. `karate.mockKeepAlive: true`
avoids the line.

In `fast` mode a stopped mock does not release its outbound HTTP clients, for
example those used by `karate.proceed()`. `wait` mode releases them.

`karate.mockKeepAlive: true` restores keep-alive. A same-scenario restart on one
port can then fail on the second call with `NoHttpResponseException`, because
the client reuses its pooled connection to the stopped listener. Karate's client
checks an idle pooled connection only after 2 seconds, and a mock stops faster
than that.

`karate.mockStopMode` controls what `stop` and `stopAll` wait for:

- `fast` (default) returns once the port refuses connections and can be bound
  again, for fixed and dynamic ports, for at most 70 seconds.
- `wait` returns once Karate has shut the server down (`stopAndWait`).

If the port is still held after the wait, `stop` throws and the mock is dropped
from the registry.

On Linux, ato binds a placeholder socket to each fixed mock port when a mock
first uses it and keeps it until the process exits. Without it, an outbound
connection from the same host, or one of ato's own connect probes, can take the
port as its local port while no mock listens. The kernel then keeps the port
for about 60 seconds, so the next start waits and can fail with
`still in use after 70000ms`. The placeholder never listens, so connections to
the port are refused and the mock binds next to it. While ato runs, other
processes cannot listen on that port without `SO_REUSEADDR`. Dynamic ports are
not reserved. If another socket holds the port when a mock starts, ato logs a
warning and reserves the port again when the mock stops.

The placeholder exists only after the first start on a port. In CI, also keep
fixed mock ports out of the kernel's ephemeral range
(`net.ipv4.ip_local_port_range`), or reserve them, for example with
`docker run --sysctl net.ipv4.ip_local_reserved_ports=<ports>`.

Features read both settings through `ApiTestOrchestrator.fromEnvironment()`, so
they come from the config file described in
[Where Feature Config Comes From](../README.md#where-feature-config-comes-from).
