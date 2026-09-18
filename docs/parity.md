# .NET → Java feature parity and verification

This inventory compares the audited sibling `pipelogiq-sdk-net` source with this Java implementation. It describes capability parity, not source or binary compatibility. The Java public API uses Java names, records, `Duration`, `Instant`, `AutoCloseable`, factories and `CompletableFuture`; Microsoft dependency injection and `CancellationToken` are not ported as emulation layers.

**Verification is layered.** A fixture test exercises the real implementation with a controlled HTTP peer or scripted planner. A live test uses the locally running Pipelogiq/RabbitMQ/PostgreSQL/Redis services. Neither proves a paid model provider or a Telegram account works in production. Skipped tests are not passes. The archived per-run XML and summaries linked in [release verification](release-0.5.0.md), produced by the strict Lab runner, are authoritative; a test's presence in this table is not a claim that every execution passed. Subsequent package builds may clear temporary `target/surefire-reports` directories.

## Artifact mapping

| .NET package | Java artifact (`io.pipelogiq`) | Responsibility |
|---|---|---|
| PipelogiqSDK.Core | pipelogiq-sdk-core | API, builders, execution contracts and worker lifecycle |
| PipelogiqSDK.Http | pipelogiq-sdk-http | HTTP gateway worker |
| PipelogiqSDK | pipelogiq-sdk-amqp | RabbitMQ worker and confirmed results |
| PipelogiqSDK.Agent | pipelogiq-sdk-agent | Durable agent, providers, tools, approval, notifications, Telegram |
| PipelogiqSDK.Redis | pipelogiq-sdk-redis | Redis sessions and memory |
| PipelogiqSDK.Postgres | pipelogiq-sdk-postgres | JDBC PostgreSQL sessions and memory |
| PipelogiqSDK.Testing | pipelogiq-sdk-testing | Scripted planner and production-handler harness |

Java targets Java 17 bytecode and uses Maven. The development toolchain runs JDK 21. There is no dependency on Spring. Consumers may integrate handler factories and `DataSource` with their own container.

## Core API, builders and workers

| .NET public capability | Java equivalent and differences | Verification |
|---|---|---|
| `PipelogiqApiClient`, `BaseApiClient`, `PipelineService` | `core.api.PipelogiqApiClient`; explicit immutable options and optional caller-owned `HttpClient`; sync/async requests | `CoreContractsTest`; live API suite |
| Pipeline create/get/get-by-idempotency/cancel | `createPipeline`, `getPipeline`, `getPipelineByIdempotencyKey`, `cancelPipeline` | Core contracts and live pipeline tests |
| Idempotent create conflict/replay | `withIdempotencyKey`; encoded key lookup; server remains authoritative | Live pipeline tests |
| Standalone event create | `EventBuilder` creates an event pipeline through the common creation route | Live HTTP/AMQP suite |
| Append stages and resume approval | `appendStages`, `resumeStage`; execution results may append transactionally | Core contracts; harness; live agent suite |
| Worker bootstrap/heartbeat/events/shutdown | Same endpoint operations and wire JSON | HTTP fixture tests; live workers |
| Acquire/renew leases | Same execution fencing IDs and lease APIs | HTTP fixture tests; live workers |
| Pull/ack/result HTTP gateway | `pullJob`, `ackJob`, `postStageResult` | `HttpPipelineRunnerTest` |
| Schedule upsert/get/list/history/pause/resume/archive/trigger | Named methods on API client | Core contracts; live schedule suite |
| API HTTP errors, cancellation, timeouts, Retry-After | `ApiException`, Java HTTP timeout and interrupt/cancellation handling | Core contracts and HTTP fixtures |
| `PipelineBuilder.WithAction<T>` and named handlers | `withAction(Class,...)` or explicit stage/handler names; factories registered separately | Core and handler tests |
| `AsEvent<T>` inside an ordered pipeline | `asEvent(name,handler)`; server event hardening required, same as current .NET | Live HTTP/AMQP mixed event suite |
| Metadata labels and old keywords | `addLabel`; legacy `pipelineKeywords`/`keywords` wire names retained. No new Java keyword aliases | Core contracts |
| Typed/sensitive creation context | `addContextItem`, `addSensitiveContextItem` with JSON values and compatible primitive type names | Core contracts; live context tests |
| Ambient API-key fallback and `SetApiKey` | Deliberately replaced by explicit `PipelogiqOptions`/client per builder. No process-global credentials | Core option-isolation tests |
| Cron/interval/once schedule builder | `ScheduleBuilder.cron`, `every`, `runOnceAt` with timezone/whole-second validation | Core contracts; live clock scenarios |
| Schedule overlap, catch-up, jitter | `overlapPolicy`, `catchup`, `jitter`; server executes policy | Serialization covered; each policy's concurrent execution needs server tests |
| Application log builder and labels | `LogBuilder`; logs do not accept pipeline execution context | Core contracts; live logging |
| Every `StageOptions` property | runNextIfFailed, retryInterval, timeOut/timeout, maxRetries, retryOnErrorCodes, backoff, maxRetryInterval, jitter, dependsOn, runInParallelWith, failIfOutputEmpty, notifyOnFailure, runAsUser | Core wire contract tests; runtime policy is server-owned |
| Runner options | Explicit API/key, worker/instance/version/environment, capabilities, metadata, timeout and drain options. API/drain defaults match .NET 30s | Core/HTTP fixtures |
| `AppId` legacy option | Not exposed: application identity comes from authenticated bootstrap | Deliberate compatibility cleanup |
| Insecure server-certificate switch | No trust-all switch. Inject a configured Java `HttpClient`/trust store when private certificates are needed | Java adaptation; private TLS setup is consumer-owned |
| Queue assert-only/client-owned provisioning | `clientOwnedTopology(false/true)`; default asserts server-owned queues | AMQP implementation and live broker suite |
| `IStageHandler`, typed handler reflection | `StageHandler<T>`, explicit `Class<T>` and factory in `HandlerRegistry`; Java erasure prevents recovering every generic input type | `HandlerRegistryTest` |
| Invocation DI scope disposal | Factory-created `AutoCloseable` handlers close after each invocation; registered singleton instances remain caller-owned | `HandlerRegistryTest` |
| Stage execution context | `StageContext`: IDs, attempt, executionId, idempotency key, timeout, cancellation, typed lookup and log methods | Handler fixtures and harness |
| Context merge, deletion, sensitivity | Case-insensitive keys, JSON patches, explicit tombstones and preserved sensitivity | Handler fixtures; harness real stage boundaries; live core suite |
| Structured result classifications | `StageResult`: success/failure, validation, upstream, timeout, rate limit, transport unavailable, business rejection, invalid state, missing data, explicit terminal/retryable codes | Handler fixtures; live failure suite |
| Append stages, waiting approval, next-stage and failure continuation | `StageResult.append`, waitingForApproval, nextStageId, runNextIfCurrentFailed | Handler fixtures; harness; live agent suite |
| Generic approval rejection completion | Current server terminates a rejected pipeline when no executable/in-flight work remains; independent branches and explicit failure continuations finish first | Added SQLite + migrated PostgreSQL regression tests and repeated Go race runs after the Java Lab exposed a stuck Pending pipeline |
| W3C tracing and `Activity` propagation | `TraceContext`/scope plus traceparent/tracestate; wire propagation is preserved. This is not a .NET `ActivitySource` clone | Handler/core tests; collector integration is application-owned |
| Graceful stop, in-flight cancellation, leases, heartbeat, reconnect | `HttpPipelineRunner`/`AmqpPipelineRunner`, `stop(Duration)`, `close()` | HTTP fault fixtures, AMQP confirm fixtures, live worker tests |
| Publisher confirms, nack/return, acknowledgement ordering | AMQP confirmed publisher; original delivery acknowledged only after result publish is confirmed | `ConfirmedPublisherTest`; live broker suite |

## Agent public capabilities

| .NET capability | Java mapping | Verification and limits |
|---|---|---|
| `CreateAiAgent` extension | `AgentPipeline.create(OrchestratorInput, options/client)` | Core creation + live agent entrypoint |
| AgentBuilder/service/runner extensions | `AgentOptions`, `ToolRegistry`, `AgentRuntime.registerHandlers(runner.registry())`; explicit dependency injection | Harness executes the registered production handlers |
| Six public agent handlers | `AgentRuntime.orchestrate/think/tool/confirmation/review/respond`; same six handler names from `AgentConstants` | Harness; live agent suite |
| Plan-and-execute | Ordered plan tools, contiguous mutation confirmation groups and final synthesis | Harness approval/rejection; live agent suite |
| ReAct loop | Native tool calls, results/history, done decisions, think limit and recovery from tool domain errors | Harness; agent fixtures; live agent suite |
| Exact approved mutations | Approval resumes the stored tool names/parameters; no planner regeneration of approved actions | Harness and live approval scenarios |
| Rejection and safe continuation | Rejected mutation stages skipped before responder/think continuation | Harness; server-backed rejection scenario |
| Explicit waiting state | Confirmation does not imply approval; harness also requires an explicit scripted decision | Harness waiting/approve/reject tests |
| Notification failure handling | Confirmation delivery failure blocks mutation; final delivery failure retains `agent:finalResponse` fallback | Harness has separate assertions for both behaviors |
| Session continuity | `AgentSessionStore` injected into runtime; history loaded on first think, saved by responder | Harness multi-run session test; persistent-store tests |
| Memory recall | `AgentMemoryStore`; relevant memory is injected as untrusted data | Store ranking tests; runtime implementation |
| `ILlmPlanner`, `ClaudeLlmPlanner` | `Planner` and built-in `LlmPlanner` implementing Anthropic Messages, OpenAI Chat Completions, Ollama Chat | Real loopback HTTP provider fixtures; external providers not configured |
| Native provider tool calls and JSON decisions | Parse text JSON and provider tool-call envelopes; validate malformed/empty responses | Provider fixtures |
| Provider catalogs, model and step routers | `Map<Provider,Connection>`, `Map<Step,Route>`; run-safe provider/model hints via `RunOverrides` | Provider routing fixtures; credentials remain worker-owned |
| Critic off/final/mutating/every-step | `AgentOptions.CriticMode`; worker settings and per-run overrides | Harness fail-closed and agent fixtures |
| `IAgentCritic`, Claude/OpenAI critics/resolver | `Critic`, built-in `LlmPlanner.review`; provider/route selection replaces a resolver object | Provider fixtures; live external critics not configured |
| Critic feedback, rejection cap, fail-open/closed | Runtime sends feedback back to think and blocks unsafe mutations when configured closed | Harness fail-closed test; agent fixture suite |
| Per-run input-token/cost budget | `maxInputTokensPerRun`, `maxCostUsdPerRun`; long cumulative usage, terminal BUDGET_EXCEEDED and one warning | Harness regression: last think crossing budget cannot return success |
| Prompt caching | Anthropic cache-control blocks and OpenAI stable prompt-cache keys | Provider request/usage fixtures |
| Usage and model cost accounting | Input/output/cache counters, per-model summary, built-in estimates and optional caller prices. Built-in model lookup uses the same exact case-insensitive tables as .NET: unknown Anthropic models fall back to Sonnet rates; unknown OpenAI models to gpt-4.1 rates. Costs round to six decimals with midpoint-to-even, matching .NET `Math.Round(decimal, 6)` | Provider fixtures cover every table entry, case variants, unknown names containing known family names, and midpoint rounding; estimates are not billing hard caps |
| Attachment categories | `Attachment`; images, Anthropic PDF documents, Ollama images. Audio requires transcription | Provider fixtures; no real model vision evaluation |
| Native tool handlers and typed helper | `NativeTool` / `TypedNativeTool<T>` with schema-validated map or typed DTO and `StageContext`; register with `ToolRegistry` | Harness exercises real validation/policy before invocation |
| Tool policy/allow-all | `ToolPolicy`; default allow-all or explicit application policy | Harness denied tool never invokes fixture |
| HTTP tools | Target/base URL, HTTP method, path/query/body parameters, named targets and mutation classification | Tool loopback HTTP fixtures; server agent scenario |
| Tool schemas and normalization | Required/unknown parameters, nested objects/arrays, enum, integer/number/bool coercion, formats | Tool fixture suite |
| Prior-result and context references | `{{ref:key.path}}`, `{{context:key}}`, `{{payload:key}}` with nested/index access | Tool fixtures; live HTTP/OpenAPI scenario |
| Static/header-template/auth precedence | `TargetApi`, `AuthHeader`, tool overrides; case-insensitive headers | Tool fixtures |
| Tool progress and prompt context injection | Agent/tool progress messages and contextInjectionKeys | Agent/runtime fixtures |
| OpenAPI JSON/YAML and Swagger import | `OpenApiToolLoader`, local/HTTP source, auth headers, include/exclude operations/tags/path prefixes, target mapping, mutation methods and example depth | Parser/HTTP fixtures; live OpenAPI tool scenario |
| OpenAPI schema limits | Supported local references/allOf/nested schemas. Unsupported union, primitive/array request bodies or multipart fail explicitly and require custom tools | Documented boundary, not silent placeholder tooling |
| Lifecycle observers | `LifecycleObserver` with event-name/detail maps and composite helper; failures isolated from execution, cancellation propagated | Harness observer failure test; agent fixture suite |
| Built-in metrics | `MetricsLifecycleObserver` with matching instrument names, thread-safe totals and pluggable sink | Agent metrics fixtures; application exports to its collector |
| Telegram API and outgoing notifications | `TelegramBotClient`, `TelegramAgentChannel`, `TelegramOptions`; explicit start/close | Loopback fixtures only; external Telegram not configured |
| Telegram incoming text, photos, files, audio transcription | Stable message idempotency, session identity, allowlisted chats, max file size and optional transcriber | Telegram fixture suite |
| Telegram approve/reject authorization | Fetches current pipeline; binds application, pipeline, stage, waiting state, handler, reply route, chat and initiating user before resuming | Telegram security fixtures; no real bot token used |

## Persistent stores: exact compatibility contract

| Behavior | Redis Java/.NET | PostgreSQL Java/.NET | Evidence |
|---|---|---|---|
| Session data | JSON array, PascalCase `Type/ToolName/Content/Approved`; reads accept camel/Pascal case | Same JSON in JSONB `history` | Codec unit tests and both real SDKs |
| Session key | `{prefix}:session:{sessionId}`, default prefix `pipelogiq` | No prefix by default; configured prefix becomes `{UTF16Length}:{prefix}:{sessionId}` | Real bidirectional exchange uses emoji prefix |
| Session expiration | Default 2h; save refreshes; load does not | Default 2h; `expires_at > now()`; reads do not refresh | Live TTL tests |
| Session save/concurrency | Whole-history replacement, last writer wins | Upsert with whole-history replacement | Live reconnect/upsert tests; no stronger concurrency guarantee implied |
| Session deletion | Exact key | Exact namespaced row; `deleteExpired()` affects only configured namespace, or all expired rows with no prefix | Live cleanup isolation test |
| Memory storage | `{prefix}:memory:{sessionId}` list; append preserves duplicate IDs | `pipelogiq_memory`; namespaced ID and session; duplicate ID ignored | Live duplicate tests; deliberately preserves backend differences |
| Memory expiration | No TTL by default; configured TTL refreshes on append, never read | No memory TTL in either SDK | Live Redis TTL assertions |
| Memory JSON | PascalCase Id/SessionId/Category/Content/StoredAt/RelevanceScore | Relational columns; timestamp normalized to UTC | Codec tests and actual .NET/Java readback |
| Recall/ranking | Space-separated case-insensitive keyword matches, descending score then newest | Same scoring on newest `maxEntries*10` candidates | Unit/live score and ordering tests |
| Schema initialization | Redis has no schema migration | `ensureSchema()` explicitly and idempotently creates the existing .NET tables/indexes | Live repeated schema initialization |
| Resource ownership | Borrowed `RedisClient` stays open; URI constructors own their pool | Caller owns `DataSource`; each operation closes its JDBC connection | Borrowed-client live test; try-with-resources implementation |
| Reconnect persistence | New Redis clients/store instances read existing values | New store/connection instances read existing values | Live reconnect tests; no claim of database-container crash recovery |

`python3 scripts/cross-language-stores.py` **passed** against the actual Lab services: a .NET process wrote both stores; Java read and asserted the values and wrote different values; a new .NET process read/asserted the Java values. The script verifies exactly two JUnit tests with zero skips and removes only its random prefix. It builds current .NET source project references; it neither publishes nor reuses stale NuGet packages. Unicode text, nullable/false/true approval, memory IDs, category and scores are checked.

The Java dependency choices are Jedis 8.0.1 (`RedisClient`, replacing removed `JedisPooled`) and pgJDBC 42.7.13. Their upstream compatibility notes support the chosen runtime: [Jedis 8 migration](https://redis.github.io/jedis/migration-guides/v7-to-v8/) and [pgJDBC downloads](https://jdbc.postgresql.org/download/).

## Testing package

| .NET public surface | Java surface | Verification |
|---|---|---|
| `MockLlmPlanner` | Scripted plan/think/synthesis, fresh deep forks, recorded invocations; additional strict/exhaustion assertions | `MockLlmPlannerTest` |
| `AgentTestScenario` | thenCallTool, thenFinishWith, thenRequestConfirmation, withPlan, withSynthesizedResponse; extra direct-answer/strict helpers | Planner and harness tests |
| `AgentTestHarness` native tools/scenarios/custom planner | Same capabilities via `withNativeTool`, `withScenario`, `withPlanner` | Actual six production handler registrations and JSON boundaries |
| Tool policy/critic/lifecycle/session/notification injection | Matching fluent methods; additional memory-store injection | Denied tool, fail-closed critic, observer isolation, multi-run sessions, notification tests |
| Explicit approval decisions | `withApprovalDecision`; no implied approval | Wait/approve/reject tests |
| Typed context and patch merge | JSON roundtrips; case-insensitive keys, tombstones and sensitive metadata | Typed value/removal test |
| Result and per-stage outcomes | `AgentTestResult`, `AgentTestStageResult`, typed getContextValue; additional recorded notifications | Responder required for success; terminal and waiting states are distinct |
| Cancellation and error handling | Thread interruption rethrown as cancellation; classified failures retained | Cancellation, provider failure and budget regressions |

This harness does not simulate retry delays, server leases, concurrent scheduling or durable transactions. Use the Lab integration suite for those. External HTTP tools are not registered through the harness; use native fixtures or the agent module's loopback HTTP tests.

## Intentional Java adaptations and remaining verification limits

- The low-level API returns Jackson `JsonNode`/`ObjectNode`, rather than mirroring every mutable .NET request/response class. The complete wire operations remain available, but compile-time DTO parity is not claimed. Agent domain models use records.
- Registration is explicit and container-neutral. .NET extension methods, `IServiceCollection`, hosted-service integration, reflection-based generic inference and deprecated global credentials are replaced by Java constructors/factories/lifecycle methods.
- The keyword spelling and deprecated `Max*PerSession` budget aliases are not introduced. Labels remain distinct classification metadata; context is execution data. Existing legacy wire field names are preserved.
- Shared PostgreSQL schemas and persisted Redis values are interoperable. This does not imply that arbitrary .NET CLR objects or assembly-qualified type names can be reconstructed as Java classes; use JSON DTOs and typed Java conversion.
- No paid Anthropic/OpenAI account, running real Ollama model or live Telegram bot was configured for this verification. Local fixture success must not be relabeled as external-service success.
- PostgreSQL and Redis connection timeout/pool tuning belongs to the injected `DataSource`/`RedisClient`. Java store calls are synchronous; application code may wrap them in its executor. They do not accept .NET cancellation tokens.
- Server policy options are serialized by the Java SDK. Every possible overlap/catch-up/dependency/rate/circuit combination is not re-proven by the SDK unit tests; the server's policy suite remains necessary.

## Public type inventory

The following groups account for the audited .NET public types, including transport DTO families. Different Java grouping is deliberate; an omitted Java class name must not be interpreted as an omitted endpoint. Internal serializer/runtime helpers and example classes inside XML documentation are not public SDK features.

| .NET public types | Java equivalent |
|---|---|
| `ServiceCollectionExtensions`, `CoreServiceCollectionExtensions`, `HttpServiceCollectionExtensions`, `PipelineRunner`, `HttpPipelineRunner` | Explicit core options/client, `AmqpPipelineRunner`, `HttpPipelineRunner` |
| `IStageHandler`, `IStageResult`, `IClassifiedStageResult`, `IStageContext`, `IStageExecutionContext`, `StageExecutionData`, `StageExecutor`, `StageResult` | `StageHandler`, `StageResult`, `StageContext`, `HandlerRegistry` |
| `PipelineContextBuilder`, `PipelineLogger`, `StageContextExtension` | Typed StageContext get/put/remove/log methods |
| `BaseApiClient`, `PipelineService`, `PipelogiqApiClient`, `PipelogiqApiException` | PipelogiqApiClient, ApiException |
| `BaseBuilder`, `MetadataBuilder`, `PipelineBuilder`, `EventBuilder`, `LogBuilder`, `ScheduleBuilder` | Corresponding concrete Java builders; common metadata methods |
| `PipelogiqRunnerOptions`, `QueueProvisioningMode`, `PipelineChannels` | PipelogiqOptions and bootstrap topology; constants remain wire details |
| `ContextItem`, `KeywordDto`, `LabelDto`, `LogDto`, `StageLogDto` | Jackson wire nodes, StageContext encoding, builder methods |
| `PipelineCreateRequest`, `PipelineDto`, `PipelineResponse`, `PipelineIdempotencyKeyRequest`, `IdempotentPipelineCreateResponse`, `PipelineStatuses`, `StageStatuses` | JSON API payloads/responses and server status strings |
| `StageCreateRequest`, `StageInfo`, `StageDto`, `StageNextDto`, `StageOptions`, `StageResultDto`, `StageErrorCodes` | StageOptions, StageResult and JSON dispatch/result |
| `AppendStagesRequest`, `AppendStagesResponse`, `ResumeStageRequest`, `StageLeaseRequest`, `StageLeaseResponse` | API JSON requests/responses |
| `PullJobRequest`, `PullJobResponse`, `AckJobRequest`, `StageResultAcceptedResponse` | HTTP worker/API JSON contracts |
| `WorkerBootstrapRequest`, `WorkerBootstrapResponse`, `WorkerApplicationConfig`, `WorkerMessageBrokerConfig`, `WorkerQueuesConfig`, `WorkerHeartbeatConfig`, `WorkerObservabilityConfig`, `WorkerEventRequest`, `WorkerEventItem`, `WorkerHeartbeatRequest`, `WorkerShutdownRequest` | Bootstrap/runtime JSON contracts and PipelogiqOptions |
| `ScheduleDefinition`, `ScheduleKind`, `OverlapPolicy`, `CatchupPolicy`, `ScheduleStatus`, `ScheduleUpsertRequest`, `ScheduleResponse`, `ScheduleHealth`, `ScheduleRunResponse`, `ScheduleListResponse`, `ScheduleRunListResponse`, `ScheduleTriggerRequest`, `ScheduleTriggerResponse` | ScheduleBuilder validated values and API JSON contracts |
| `AgentOptions`, `AgentCriticOptions`, `AgentProgressOptions`, `AgentTokenBudget`, `AgentModelRouter` | AgentOptions fields and typed provider routes |
| `AgentCriticMode`, `AgentLlmProvider`, `AgentLlmStep`, `AgentLlmStepRouter`, `AgentLlmStepRoute`, `AgentProviderCatalog`, `AgentProviderConnection`, `AgentRunOverrides` | CriticMode, Provider, Step, Route, Connection, RunOverrides and enum-keyed maps |
| `AgentPipelineBuilderExtensions`, `AgentRunnerExtensions`, `AgentServiceExtensions`, `AgentBuilder` | AgentPipeline, AgentRuntime registration and injection |
| `AgentOrchestratorHandler`, `AgentThinkHandler`, `AgentToolHandler`, `AgentConfirmationHandler`, `AgentCriticHandler`, `AgentResponderHandler` | AgentRuntime handler methods with identical registered names |
| `AgentAttachment`, `AgentConversationTurn`, `AgentMemoryEntry`, `AgentReplyTarget`, `AgentOrchestratorInput`, `AgentPlan`, `AgentThinkDecision`, `AgentThinkAction`, `AgentToolCall`, `AgentToolResult`, `AgentTextResult` | Attachment, ConversationTurn, MemoryEntry, ReplyTarget, OrchestratorInput, Plan, Decision/action strings, ToolCall, ToolResult, TextResult |
| `AgentToolCallInput`, `AgentConfirmationInput` | Internal stage JSON shapes; not separate public Java records |
| `AgentToolDefinition`, `AgentToolParam`, `AgentTargetApiDefinition`, `AgentAuthHeaderDefinition`, `AgentToolOutput` | ToolDefinition, ToolParam, TargetApi, AuthHeader, NativeTool.Output |
| `AgentCriticDecision`, `AgentCriticVerdict`, `AgentLlmUsage`, `AgentLlmUsageSummary`, `AgentLlmModelUsageSummary`, `AgentStageOutput` | CriticVerdict, Usage, StageOutput and usage-summary JSON; not identical DTO classes |
| `ILlmPlanner`, `ClaudeLlmPlanner`, `IAgentCritic`, `ClaudeCritic`, `OpenAiCritic`, `IAgentCriticResolver`, `DefaultAgentCriticResolver` | Planner, LlmPlanner, Critic and provider route resolution |
| `IAgentToolHandler`, `AgentToolHandlerBase`, `IAgentToolRegistry`, `IAgentToolPolicy`, `AgentToolExecutionContext`, `AllowAllToolPolicy` | NativeTool, TypedNativeTool, ToolRegistry, ToolPolicy, StageContext; default allow-all function |
| `OpenApiLoadOptions`, `OpenApiToolLoader` | OpenApiToolLoader.Options and OpenApiToolLoader |
| `IAgentLifecycleObserver`, `AgentToolLifecycleEvent`, `AgentApprovalLifecycleEvent`, `AgentSessionLifecycleEvent`, `AgentBudgetLifecycleEvent`, `MetricsLifecycleObserver` | LifecycleObserver event detail maps, composite helper, MetricsLifecycleObserver |
| `AgentNotification`, `AgentNotificationDispatchResult`, `IAgentNotificationChannel`, `IAgentNotificationRouter`, `IAgentNotifier`, `AgentNotificationRouter` | Notification, NotificationChannel, NotificationRouter; success is returned normally and failure throws |
| `TelegramAgentChannelOptions`, `TelegramAgentChannelServiceCollectionExtensions` | TelegramOptions and explicitly started TelegramAgentChannel |
| `IAgentSessionStore`, `IAgentMemoryStore`, `InMemoryAgentSessionStore`, `InMemoryAgentMemoryStore` | AgentSessionStore, AgentMemoryStore, InMemorySessionStore, InMemoryMemoryStore |
| `RedisAgentSessionStore`, `RedisAgentMemoryStore`, `RedisAgentStoreExtensions` | RedisAgentSessionStore, RedisAgentMemoryStore; runtime constructor injection |
| `PostgresAgentSessionStore`, `PostgresAgentMemoryStore`, `PostgresAgentStoreExtensions` | PostgresAgentSessionStore, PostgresAgentMemoryStore; runtime constructor injection |
| `AgentTestHarness`, `AgentTestStageResult`, `AgentTestResult`, `AgentTestScenario`, `MockLlmPlanner` | Same names with Java fluent/accessor conventions |
