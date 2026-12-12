# Mock Servers

## Restarting a Mock on the Same Port

Mocks run on a shared daemon Netty `EventLoopGroup` with explicit `SO_REUSEADDR`
and per-mock channel groups. By default (`karate.mockKeepAlive: false`), mocks
add `Connection: close` and close the channel after flush on every non-1xx
response (including 200, 404, 500, CORS preflight, and `karate.proceed()`, while
leaving `100 Continue` untouched). A `Connection` header set by the mock feature
is kept. Clients hold no stale pooled connection to a stopped mock, so a
scenario can stop a fixed-port mock, start it again on the same port, and call
it with the same HTTP client without `NoHttpResponseException`.

When `start` targets a fixed port that already runs a mock with the same TLS
context and `keepAlive` setting, ato swaps the `MockHandler` in place without
closing or re-binding the socket. Parsed mock features and TLS `SslContext`
instances (PEM files keyed by path/mtime/size, and the self-signed fallback) are
cached across starts.

In `fast` mode a stopped mock releases its outbound HTTP clients only when idle.
`wait` mode waits for in-flight handler tasks to complete before releasing them.

`karate.mockKeepAlive: true` restores keep-alive. A same-scenario restart on one
port can then fail on the second call with `NoHttpResponseException`, because
the client reuses its pooled connection to the stopped listener. Karate's client
checks an idle pooled connection only after 2 seconds, and a mock stops faster
than that.

`karate.mockStopMode` controls what `stop` and `stopAll` wait for:

- `fast` (default) closes the listener and active channels immediately and returns
  once the port refuses connections (IPv4 and IPv6 loopback) and can be bound
  again, for fixed and dynamic ports, for at most 70 seconds.
- `wait` additionally waits for in-flight mock handler tasks to finish and
  releases outbound HTTP clients.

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

Configure `karate.mockPorts: [...]` to pre-reserve fixed mock ports at startup
before database pools or apps open outbound connections. Without `mockPorts`,
the placeholder exists only after the first start on a port. In CI, also keep
fixed mock ports out of the kernel's ephemeral range
(`net.ipv4.ip_local_port_range`), or reserve them, for example with
`docker run --sysctl net.ipv4.ip_local_reserved_ports=<ports>`.

Features read both settings through `ApiTestOrchestrator.fromEnvironment()`, so
they come from the config file described in
[Where Feature Config Comes From](../README.md#where-feature-config-comes-from).
