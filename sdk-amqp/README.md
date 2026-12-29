# AMQP worker (`com.pipelogiq:pipelogiq-sdk-amqp`)

Artifact: **`com.pipelogiq:pipelogiq-sdk-amqp:0.5.1`** on [Maven Central](https://central.sonatype.com/artifact/com.pipelogiq/pipelogiq-sdk-amqp). Documented minimum server: `v0.5.0` with migrations; tested with Community server `v0.5.2`. Licensed under the [MIT License](../LICENSE).

The default [`pipelogiq-sdk`](../sdk-runtime/README.md) dependency already includes it: select `transport: amqp` in the same [configuration](../docs/configuration.md) while keeping stage classes and producer code unchanged. Add `pipelogiq-sdk-amqp` directly only when assembling lower-level modules manually:

```xml
<dependency>
  <groupId>com.pipelogiq</groupId>
  <artifactId>pipelogiq-sdk-amqp</artifactId>
  <version>0.5.1</version>
</dependency>
```

Minimal direct AMQP runner example using `Order`, `ValidateOrder`, and `RecordOrder` from [getting started](../docs/getting-started.md#input-and-stages) (no `pipelogiq-sdk` facade dependency required; both the HTTP control plane and RabbitMQ must be reachable — when using the server's pre-built `make compose-latest-up` registry stack, RabbitMQ stays private on the `pipelogiq` Docker network, so run this worker on `--network pipelogiq` with `PIPELOGIQ_API_URL=http://pipelogiq-app:8081`, or use `make compose-up` locally with `PIPELOGIQ_RABBITMQ_URL=amqp://guest:guest@localhost:5672/`):

```java
import java.time.Duration;

var options = PipelogiqOptions.builder()
    .apiUrl(System.getenv("PIPELOGIQ_API_URL"))
    .apiKey(System.getenv("PIPELOGIQ_API_KEY"))
    .rabbitMqUrl(System.getenv("PIPELOGIQ_RABBITMQ_URL"))
    .workerName("amqp-worker")
    .build();
try (var runner = new AmqpPipelineRunner(options)) {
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

`start()` returns the worker lifetime future immediately on a background daemon thread; `awaitReady(...)` confirms bootstrap and RabbitMQ connectivity within 30 seconds, and `lifetime.get()` keeps the worker alive inside the `try`-with-resources scope to execute stages submitted after startup. Send `Ctrl+C` / `SIGTERM` to invoke `runner.stop(...)`, drain active deliveries, and close the runner cleanly. Leaving `PIPELOGIQ_RABBITMQ_URL` unset uses the broker address returned by `/workers/bootstrap`.

`io.pipelogiq.sdk.amqp.AmqpPipelineRunner` shares handler registration, context patches, tracing, execution leases, timeout classification, and graceful cancellation with the HTTP worker. See [worker lifecycle](../sdk-http/README.md).

The runner obtains broker and queue configuration from `/workers/bootstrap`; `rabbitMqUrl` can override the connection address for local/container networking. Following the .NET/control-plane convention, a URL ending in a lone `/` selects the default `/` virtual host. Encoded and custom virtual hosts retain their meaning.

Queues are server-owned by default. The worker probes existing queues and waits for missing handler queues, which may be created only when the first pipeline is dispatched. Readiness means the broker/control-plane connection works; heartbeat metadata reports missing subscriptions and the worker is degraded until they appear. `clientOwnedTopology(true)` explicitly permits durable queue creation using the server-compatible retry queue arguments. Declaration conflicts fail configuration instead of repeatedly changing topology.

Results are persistent publications with `mandatory=true` and publisher confirmations. An unroutable return or failed confirmation prevents acknowledgement of the source delivery. When enabled by the server, retry deliveries use the configured `.dlq` queue and preserve message identity, headers, and content type; a failed retry publication retains the original delivery. RabbitMQ channel access is serialized where required.

Broker disconnects restart bootstrap and rebuild subscriptions with current configuration. Heartbeats include connection state, queue coverage, lag, CPU/memory, and execution counters. Historical unleased stage deliveries remain readable, with a terminal-state guard; new executions use the fenced lease protocol. Delivery is at least once: deduplicate external side effects with a stable business-action key or pipeline/stage identity appropriate to that action. An execution ID changes across retries and cannot alone deduplicate them. Pipeline creation idempotency is separate from side-effect idempotency.

See [worker lifecycle and DI](../docs/workers.md), [typed pipelines](../docs/workflows.md), and [troubleshooting degraded subscriptions](../docs/troubleshooting.md). The `PIPELOGIQ_RABBITMQ_URL` override is intended for network-layout differences, not a requirement for normal bootstrap.
