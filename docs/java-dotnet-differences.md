# Java and .NET

The server and persisted workflow concepts are shared. Language-specific APIs use Java ownership and concurrency conventions.

| .NET | Java |
| --- | --- |
| `Task<T>` / cancellation tokens | `CompletableFuture<T>` for client submission; cooperative `StageContext` cancellation and interruptible worker threads |
| `IStageHandler<T>` | `StageHandler<T>` with an explicit input `Class<T>` at registration |
| Generic handler-name inference | Explicit wire handler name, or `Class.getSimpleName()` builder overload |
| Microsoft DI scope per execution | Factory per execution; constructor injection; `AutoCloseable` lifecycle |
| `IHostedService` | `WorkerRunner.start/awaitReady/stop/close`; host/framework controls lifetime |
| `Activity` / `ActivitySource` | W3C `TraceContext` scopes; propagation through pipeline context and worker child spans |
| `Newtonsoft.Json` / `System.Text.Json` | Jackson with Java time support and case-insensitive .NET DTO reads |
| Typed response DTOs | `JsonNode` API responses retain all additive server fields; agent payloads use records |
| NuGet projects | Seven independently consumable Maven artifacts |
| Legacy global options / `AddKeyword` | Explicit application options or client; `addLabel` only |

No .NET binary or runtime is required by the Java SDK. The .NET fixture used for compatibility testing is development tooling only. No Spring dependency is required; a Spring application can provide handler factories and manage the worker as a bean.

Registration instances are caller-owned. Factory-created handlers are invocation-owned and disposed after actual execution returns, including failures. Thread interruption does not guarantee user code has stopped; timed-out results are fenced and must not be used to assume external side effects were undone.

The API has no global credential override. Create separate options/client instances for separate applications. Builders made with options own their API client; builders given a client do not close it. A caller-supplied Java `HttpClient` remains caller-owned. Use a configured TLS trust store or injected client for development certificates; Java exposes no global trust-all switch.

Context is JSON in the same `value/valueType/isSensitive/isDeleted` wire envelope. Primitive CLR type hints remain compatible; arbitrary CLR types do not become Java classes. Request a Java class with `context.get(key, MyRecord.class)` to deserialize structurally. Jackson accepts PascalCase .NET properties. Redis/PostgreSQL stores preserve the .NET storage representation and namespace rules, including Unicode namespaces.

`TraceContext` propagates W3C IDs and restores nested scopes. This is not an OpenTelemetry exporter; connect an application observability bridge if you require exported spans/metrics. Worker counters and server events are available through the runtime and server. Explicit propagation is needed when application code moves work onto its own executor.

Legacy properties deprecated in .NET are not recreated in the Java public API. Server-owned AppId is obtained from bootstrap. The Java SDK intentionally does not introduce a `keyword` alias, application-log context, or static ambient API key.
