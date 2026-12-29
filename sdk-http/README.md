# HTTP worker (`com.pipelogiq:pipelogiq-sdk-http`)

Artifact: **`com.pipelogiq:pipelogiq-sdk-http:0.5.1`** on [Maven Central](https://central.sonatype.com/artifact/com.pipelogiq/pipelogiq-sdk-http). Documented minimum server: `v0.5.0` with migrations; tested with Community server `v0.5.2`. Licensed under the [MIT License](../LICENSE).

The default [`pipelogiq-sdk`](../sdk-runtime/README.md) dependency already includes it. Use `pipelogiq-sdk-http` directly only when assembling a minimal worker with **no `amqp-client` (RabbitMQ) dependency**:

```xml
<dependency>
  <groupId>com.pipelogiq</groupId>
  <artifactId>pipelogiq-sdk-http</artifactId>
  <version>0.5.1</version>
</dependency>
```

Minimal direct HTTP runner example using `Order`, `ValidateOrder`, and `RecordOrder` from [getting started](../docs/getting-started.md#input-and-stages) (no `pipelogiq-sdk` facade dependency required; for ordinary applications, prefer `Pipelogiq.worker()` in [getting started](../docs/getting-started.md#worker-process)):

```java
import java.time.Duration;

var options = PipelogiqOptions.builder()
    .apiUrl(System.getenv("PIPELOGIQ_API_URL"))
    .apiKey(System.getenv("PIPELOGIQ_API_KEY"))
    .workerName("http-worker")
    .build();
try (var runner = new HttpPipelineRunner(options)) {
  runner.registry().register(ValidateOrder.class);
  runner.registry().register(RecordOrder.class);
  var shutdown = new Thread(() -> runner.stop(Duration.ofSeconds(10)), "pipelogiq-shutdown");
  Runtime.getRuntime().addShutdownHook(shutdown);
  try {
    var lifetime = runner.start();
    runner.awaitReady(Duration.ofSeconds(30));
    lifetime.get();
  } finally {
    try {
      Runtime.getRuntime().removeShutdownHook(shutdown);
    } catch (IllegalStateException ignored) {
      // JVM shutdown is already in progress.
    }
  }
}
```

`start()` returns the worker lifetime future immediately on a background daemon thread; awaiting `awaitReady(...)` verifies initial bootstrap and heartbeat within 30 seconds, and `lifetime.get()` keeps the runner alive inside the `try`-with-resources scope to process jobs submitted after startup. Send `Ctrl+C` / `SIGTERM` to invoke `runner.stop(...)`, which stops intake, drains in-flight work, completes `lifetime`, and lets `try`-with-resources close the runner cleanly.

`io.pipelogiq.sdk.http.HttpPipelineRunner` uses only the Java HTTP client. It implements the same `WorkerRunner` and `HandlerRegistry` contracts as the AMQP runner.

The lower-level `HttpPipelineRunner` is an SDK/framework integration API. Application code should not reproduce its lifecycle; the facade registers handlers, awaits readiness and handles shutdown. At the transport level:

- Handlers are registered before startup; readiness requires a connected session and an accepted heartbeat.
- A factory creates a fresh handler per execution attempt. The runner closes a factory-created `AutoCloseable` handler after its code finishes. `registerInstance` leaves lifetime ownership with the caller; the instance must support concurrent calls.
- One long poll per handler queue uses the server's queue pattern. Idle queues do not reserve execution slots. `maxConcurrency` bounds active delivery processing. Received jobs wait for a slot; the gateway may throttle additional pulls.
- Acquire a lease, renew it while running and reporting, post the result, then acknowledge. Transient result failures retry the same result. Expired or rejected leases suppress late publication. HTTP 401 ends the session and triggers bootstrap; unauthorized queues fail configuration.
- `stop(gracePeriod)` stops intake and permits active work to finish within the grace period. It then requests cancellation. Handlers should call `context.throwIfCancelled()` and propagate interruption/cancellation to upstream operations. Java cannot forcibly stop application code safely. A handler ignoring cancellation may remain alive until it returns; its owned scope is not prematurely disposed, and its late result is discarded.
- Stage timeout is a classified `TIMEOUT` result; arbitrary exception messages and partial context mutations are excluded from failure results. Explicit handler failures can return context patches intentionally.
- Worker requests send the application API key and `X-Worker-Session` separately. A worker token must not replace the application Bearer API key on gateway routes.

Framework adapters that require custom TLS trust or proxy settings can inject a configured `HttpClient` into `PipelogiqApiClient`, then pass that client to the runner constructor. The runner does not close caller-owned API clients. Trace context is bound on the invocation thread; propagate it explicitly when creating your own asynchronous tasks.

Configuration and lifecycle: [configuration reference](../docs/configuration.md), [worker ownership/cancellation](../docs/workers.md). Application workers use `.run()` so shutdown does not depend on manually closing a runner from another callback.
