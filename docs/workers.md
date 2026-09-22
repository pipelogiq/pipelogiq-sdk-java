# Workers and dependency injection

A worker executes stage handlers registered for one Pipelogiq application. Run it as a separate, continuously available service. Starting a worker does not create pipelines or schedules. Producer processes submit and manage work without registering handlers.

## The ordinary standalone worker

Use the classes and configuration from [getting started](getting-started.md):

```java
package example;

import io.pipelogiq.sdk.Pipelogiq;

public final class OrdersApp {
  public static void main(String[] args) {
    Pipelogiq.worker()
        .config("pipelogiq.yml")
        .stages(ValidateOrder.class, RecordOrder.class)
        .run();
  }
}
```

Register before starting. The builder validates handler names/input types and rejects duplicate names or an empty registry. `@Stage("ValidateOrder")` is a stable wire name; without it the simple Java class name is used. Plain Java registration is explicit; there is no package scan and `@Stage` does not instantiate a worker.

The default class registration creates a fresh handler for each execution attempt using an accessible no-argument constructor. Implement `StageHandler<T>` for JSON input or `NoInputStageHandler` for context-only execution. Input metadata includes concrete inherited/parameterized types; unresolved/raw generics fail early.

## Inject dependencies

Use `.configure(...)` for registrations that need factories or application-owned instances. The following replaces `.stages(RecordOrder.class)`; do not register the same handler twice:

```java
import io.pipelogiq.sdk.Pipelogiq;

// In application startup; orderService is an application-owned, thread-safe dependency.
Pipelogiq.worker().config("pipelogiq.yml")
    .stages(ValidateOrder.class)
    .configure(worker -> worker.register(
        PersistOrder.class, () -> new PersistOrder(orderService)))
    .run();
```

Here `PersistOrder` is your `StageHandler<Order>` implementation with a constructor accepting your service. The factory runs once per attempt. If the produced handler implements `AutoCloseable`, the SDK closes it after the handler actually finishes. The factory must release partial resources if its construction fails.

Choose a registration according to ownership:

| Registration | Lifetime and cleanup |
| --- | --- |
| `register(Type.class)` / `.stages(...)` | New no-argument handler per attempt; close an `AutoCloseable` handler |
| `register(Type.class, factory)` | Factory-created handler per attempt; close it if `AutoCloseable` |
| `registerInstance(Type.class, instance)` | Borrowed application singleton; never closed by the registry; must support concurrent calls |
| `registerScoped(Type.class, scopeFactory)` | Scope owns the complete invocation dependency graph |

For a container-specific invocation scope, adapt it with `StageScope.scoped`:

```java
import io.pipelogiq.sdk.core.execution.StageScope;

// Inside .configure(worker -> ...); container is your application's DI adapter.
worker.registerScoped(PersistOrder.class, () -> {
  var scope = container.openScope(); // Your AutoCloseable scope API.
  try {
    return StageScope.scoped(scope.resolve(PersistOrder.class), scope);
  } catch (RuntimeException | Error failure) {
    try { scope.close(); } catch (Exception cleanup) { failure.addSuppressed(cleanup); }
    throw failure;
  }
});
```

This is a container adaptation sketch: `openScope/resolve` belong to your container, not Pipelogiq. `StageScope.scoped` closes only the supplied scope, which must own the handler and its dependencies. It does not dispose the handler a second time. `StageScope.owned(handler)` owns the handler itself; `StageScope.borrowed(handler)` leaves cleanup to the caller. [Spring Boot](spring-boot.md) supplies a ready-made invocation scope.

## Keep the worker separate and online

`.run()` is the worker-service entry point. It validates configuration and registrations, connects, waits for readiness, installs a JVM shutdown hook and blocks until shutdown. Deploy that process independently from the API, job or CLI that creates pipelines.

Keep at least one compatible worker online whenever work may be dispatched. Run multiple replicas for capacity or availability; execution leases coordinate them. A producer needs only `Pipelogiq.connect(...)` and never starts a worker.

`WorkerHandle`, `.start()`, `.build()` and low-level runners support framework adapters such as the Spring starter and SDK integration tests. They are not the application architecture. Spring worker services should let the starter own the same dedicated worker-process lifecycle.

## Transport and readiness

Choose `transport: http` or `amqp` in the same [configuration](configuration.md). Business handlers remain unchanged.

| HTTP | AMQP |
| --- | --- |
| Uses Java HTTP client and gateway polling; no direct broker connection required | Uses RabbitMQ deliveries plus HTTP control-plane APIs |
| Readiness includes an accepted heartbeat and connected worker session | Readiness includes broker/control-plane connectivity; missing server-owned handler queues can remain degraded until the server creates them |
| Result accepted before job acknowledgement; lease renewed during work/reporting | Persistent mandatory publication with publisher confirmation before source acknowledgement |

Both use execution leases/fencing, heartbeats, reconnect handling, bounded concurrency and the same registry/context/result contract. Register the producer's exact wire names. AMQP queue creation is server-owned by default; do not turn on topology provisioning merely to hide a name mismatch. A missing subscription is reported as degraded and is repaired automatically when the server-owned queue appears. Application code does not manage subscription readiness. Transport details: [HTTP module](../sdk-http/README.md), [AMQP module](../sdk-amqp/README.md).

## Shutdown and cancellation

Stopping the dedicated worker process first ends intake, then drains active work for `drain-grace-period`, then requests cancellation. The worker renews leases while execution/reporting is valid. A lost/rejected lease prevents a late result from being published as current work.

Check `context.throwIfCancelled()` in loops and between operations, propagate interruption and use timeouts on your own I/O. Java cannot safely kill arbitrary user code. A handler that ignores cancellation may continue until it returns; its owned invocation resources remain alive until actual execution ends, and a late result is discarded. This is why [business idempotency](workflows.md#idempotency-and-side-effects) remains necessary even with leases.

Never share a mutable `StageContext` between attempts or retain it after execution. It belongs to one attempt. The SDK binds trace context on the invocation thread; application-created asynchronous tasks need explicit propagation. See [OpenTelemetry](advanced-runtime.md#export-traces-and-metrics-through-opentelemetry).
