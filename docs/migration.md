# Migration and compatibility

The Java SDK preserves Pipelogiq server and persisted-store contracts while using Java resource ownership, type tokens and asynchronous APIs. See the [feature inventory](parity.md) for the detailed cross-language mapping.

## From the lower-level Java API

Existing `PipelogiqOptions`, `PipelogiqApiClient`, `PipelineBuilder`, `ScheduleBuilder` and transport runners remain available. Adopt the facade incrementally:

| Existing integration | Recommended 0.5.1 entry |
| --- | --- |
| Construct transport, start, await readiness, install shutdown hook | `Pipelogiq.worker().config(...).stages(...).run()` for a standalone process |
| Application-managed runner lifetime | Move handlers into a dedicated worker process and use `.run()`; use the Spring starter for a dedicated Spring worker service |
| Manual JSON producer response handling | Reusable `PipelogiqClient`, typed drafts and response models |
| String handler names in producer code | Annotated handler class or shared `StageRef<T>` |
| Manual Spring lifecycle | Optional Spring Boot starter with registered stage beans |
| Explicit default session/memory store construction | `AgentRuntime.builder()` already provides per-runtime in-memory stores |
| Registering every imported OpenAPI definition separately | `.openApi(...)` or `ToolRegistry.registerAll(...)` |
| Separate store objects with unclear pool lifetime | `RedisAgentStores` / `PostgresAgentStores` pair |
| Map-only lifecycle callback handling | `TypedLifecycleObserver`, retaining old callbacks when needed |

Do not add `.stages(...)` alongside an existing explicit registration for the same wire name. Duplicate registration fails instead of silently replacing a handler. Raw/unresolved handler generic input types also fail early. Pin names with `@Stage` before a class rename.

The default agent now retains conversation history across pipelines with the same nonempty session ID in that runtime. The prior-history limit is 24 entries by default. Use `withoutSessionHistory()` if stateless execution is intentional; do not rely on omitted store configuration to disable it. Shared persistence still requires an explicitly supplied store.

Typed draft inputs are Java values serialized by the SDK. If older builder code passes already serialized JSON strings, replace them with the intended DTO/value when moving to typed drafts. The low-level wire builder remains available for integrations that deliberately handle serialized input.

Maven coordinates are `com.pipelogiq:*:0.5.1`; Java packages remain `io.pipelogiq.sdk.*`. The normal umbrella artifact is `pipelogiq-sdk`, supplied by the repository's `sdk-runtime` directory. Local installation and remote publication are separate steps.

## From .NET

| .NET concept | Java adaptation |
| --- | --- |
| Hosted service and options binding | Standalone facade or Spring lifecycle/property binding |
| Dependency injection scope | Explicit `StageScope` factory or Spring invocation scope |
| `Task<T>` / `CancellationToken` | `CompletableFuture<T>`, interruption and `StageContext` cancellation |
| Generic handler registration | `StageHandler<T>`, `NoInputStageHandler`, inferred metadata and `@Stage` |
| Activity and metrics exporters | W3C context plus optional OpenTelemetry adapter |
| NuGet packages | Maven artifacts; Spring/agent/stores/telemetry remain optional |
| CLR context DTO reconstruction | Structural JSON conversion into Java records/POJOs |

There is no process-global API-key override, manually set `AppId`, trust-all TLS switch, or new `keyword/withKeyword` alias. Use application-owned clients, authenticated bootstrap, configured Java trust and the distinct label/context methods.

JSON context envelopes, numeric agent decisions, handler names and Redis/PostgreSQL storage formats remain interoperable. Use compatible DTO fields and stable wire names; matching a .NET class/assembly name does not create a Java class. Java readers accept PascalCase/camelCase contract properties where required for interop.

Cancellation and leases prevent stale results, not arbitrary side effects after user code ignores cancellation. Neither SDK turns at-least-once delivery into exactly-once payments. Java stores are synchronous and do not accept .NET cancellation tokens. See [differences](java-dotnet-differences.md) for the remaining operational boundaries.

## Before switching a production consumer

Verify the package resolves from your intended local/remote repository, preserve application identity and stage names, keep external action idempotency stable, and run the business scenarios through the selected transport. Choose explicit ownership for clients, workers, stores and telemetry. [Testing](testing.md) describes package consumers and live Lab checks; [troubleshooting](troubleshooting.md) covers common migration symptoms.
