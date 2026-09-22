# HTTP worker

Artifact: `com.pipelogiq:pipelogiq-sdk-http:0.5.0`. The default [`pipelogiq-sdk`](../sdk-runtime/README.md) dependency already includes it. For a normal application, select `transport: http` and use the [three-call worker recipe](../docs/getting-started.md#worker-process). The lower-level runner below is for applications that explicitly own lifecycle.

`io.pipelogiq.sdk.http.HttpPipelineRunner` uses only the Java HTTP client. It implements the same `WorkerRunner` and `HandlerRegistry` contracts as the AMQP runner.

```java
import io.pipelogiq.sdk.http.HttpPipelineRunner;
import java.time.Duration;

// Inside application startup; options and business handler classes are supplied by the application.
// The application must call worker.close()/stop from its own lifecycle callback.
try (var worker = new HttpPipelineRunner(options)) {
    worker.register("ProcessOrder", Order.class, ProcessOrderHandler::new);
    var lifetime = worker.start();
    worker.awaitReady(Duration.ofSeconds(30));
    // Submit work through PipelineBuilder. Keep the process alive until shutdown.
    lifetime.join();
}
```

- Register before `start`. `start()` returns the worker lifetime future; `awaitReady` waits for a connected session and an accepted heartbeat.
- A factory creates a fresh handler per execution attempt. The runner closes a factory-created `AutoCloseable` handler after its code finishes. `registerInstance` leaves lifetime ownership with the caller; the instance must support concurrent calls.
- One long poll per handler queue uses the server's queue pattern. Idle queues do not reserve execution slots. `maxConcurrency` bounds active delivery processing. Received jobs wait for a slot; the gateway may throttle additional pulls.
- Acquire a lease, renew it while running and reporting, post the result, then acknowledge. Transient result failures retry the same result. Expired or rejected leases suppress late publication. HTTP 401 ends the session and triggers bootstrap; unauthorized queues fail configuration.
- `stop(gracePeriod)` stops intake and permits active work to finish within the grace period. It then requests cancellation. Handlers should call `context.throwIfCancelled()` and propagate interruption/cancellation to upstream operations. Java cannot forcibly stop application code safely. A handler ignoring cancellation may remain alive until it returns; its owned scope is not prematurely disposed, and its late result is discarded.
- Stage timeout is a classified `TIMEOUT` result; arbitrary exception messages and partial context mutations are excluded from failure results. Explicit handler failures can return context patches intentionally.
- Worker requests send the application API key and `X-Worker-Session` separately. A worker token must not replace the application Bearer API key on gateway routes.

For custom TLS trust or proxy settings, inject a configured `HttpClient` into `PipelogiqApiClient`, then pass that client to the runner constructor. The runner does not close caller-owned API clients. Trace context is bound on the invocation thread; propagate it explicitly when creating your own asynchronous tasks.

Configuration and lifecycle: [configuration reference](../docs/configuration.md), [worker ownership/cancellation](../docs/workers.md). For application code that does not already manage process lifetime, prefer `.run()` so shutdown does not depend on manually closing a runner from another callback.
