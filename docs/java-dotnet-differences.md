# Java and .NET

See the [documentation index](index.md) for task-oriented usage and [migration guide](migration.md) for adapting an existing integration.

Both SDKs use the same server API, execution protocol and session/memory formats. Java keeps its own concurrency and resource-ownership conventions.

| .NET | Java |
| --- | --- |
| Configuration binding and hosted worker | `Pipelogiq.worker().config(...).stages(...).run()`; optional Spring Boot starter |
| Typed stage and generic registration | `StageHandler<T>`, `NoInputStageHandler`, inferred concrete generic inputs, `@Stage` stable names |
| DI scope per execution | Explicit `StageScope` or Spring `pipelogiq-stage` scope for the entire dependency graph |
| `Task<T>` and cancellation tokens | Typed `CompletableFuture<T>`, cooperative context cancellation and thread interruption |
| Typed producer responses | `PipelogiqClient` with IDs, status enums, stage/schedule models and defensive `raw()` access |
| `ActivitySource` and metrics | W3C `TraceContext`; optional OpenTelemetry bridge and metric observer |
| NuGet packages | Ten Maven libraries; the default `pipelogiq-sdk` dependency includes both transports |
| Hosted agent registration | `AgentRuntime.builder()` plus worker registration; in-memory sessions/memory by default |
| Legacy keyword aliases | Labels for classification, context for execution data; compatible legacy wire field names |

No .NET runtime or Spring framework is required for a plain Java worker. The Spring Boot 3 starter is optional. It creates a worker when stage beans exist and only a typed client in producer-only applications. A standalone non-web Spring worker needs `spring.main.keep-alive: true` or another process lifetime owner. Standalone `run()` owns the shutdown hook; embedded `start()` returns an owned handle after readiness. A closed handle is terminal.

Annotation-based producer and worker registration use the same metadata resolver, including inherited `StageHandler<List<Order>>` inputs. An annotation is optional, but relying on the simple class name makes renaming a wire-contract change. Raw/unresolved generic types fail before connection. Producers that do not reference worker classes can share `StageRef<T>` DTO contracts.

Factory handlers are invocation-owned and close after actual execution returns. `StageScope.scoped` closes the explicit invocation scope; it does not separately close the handler a second time. Borrowed singletons and external clients remain caller-owned. Spring singletons may execute concurrently; scoped/prototype stages are created per invocation and cleaned up by Spring. Thread interruption cannot guarantee arbitrary user code has stopped. Delivery is at least once, so external side effects require business idempotency.

There is no global credential override. Use a separate configuration/client per application. Typed drafts reuse that client; they do not allocate a connection per pipeline. A client created with options owns its low-level client, while a supplied low-level client remains borrowed. Cancelling an async request or bounded polling wait does not undo a request already accepted by the server and does not cancel a durable pipeline.

Context uses the same JSON `value/valueType/isSensitive/isDeleted` envelope as .NET. Request `context.require(key, MyRecord.class)` for required data or `get` for optional data. Missing/null required values are classified separately from incompatible present values. CLR type names do not reconstruct Java objects; structural DTO conversion is used. Jackson accepts PascalCase .NET properties. Redis/PostgreSQL namespaces and persisted values remain interoperable.

Tracing is optional. The OpenTelemetry adapter reads the application's current span and exports real worker spans, with failures isolated from business execution. Bridge installation is explicitly process-wide and reversible; exporter configuration/lifetime is application-owned. Application-created executor work still needs explicit context propagation.

Prior in-memory conversation history is limited to 24 turns by default, matching the .NET default. Stores remain replaceable, and stateless behavior is explicit through `withoutSessionHistory()`. These defaults are process-local; persistence requires Redis or PostgreSQL. Runtime protocol and behavior tests do not establish live model quality, provider billing or real Telegram delivery.

See the [parity matrix](parity.md), [advanced integrations](advanced-runtime.md) and [current validation](ergonomics-verification.md).
