# Agent runtime, stores, Telegram and OpenTelemetry

[Documentation index](index.md) · [Agent reference](../sdk-agent/README.md) · [Runnable examples](../examples/README.md)

All examples use `com.pipelogiq` Maven coordinates at `0.5.1`; Java imports remain `io.pipelogiq.sdk.*`. The agent stays independent of Spring. Configure the runtime, tools, stores and notification channels before starting workers. Keep the worker alive for as long as it must accept work.

## Agent construction

Add `pipelogiq-sdk-agent` alongside the default `pipelogiq-sdk` dependency. This worker uses the fluent agent builder and the same YAML configuration as ordinary stages; the SDK owns connection lifetime, the reasoning loop, parameter validation, tool execution and response stages.

```java
import io.pipelogiq.sdk.agent.AgentRuntime;
import io.pipelogiq.sdk.agent.llm.Provider;
import io.pipelogiq.sdk.agent.tools.NativeTool;
import io.pipelogiq.sdk.agent.tools.ToolDefinition;
import io.pipelogiq.sdk.Pipelogiq;
import java.util.Map;

public final class AgentWorker {
  public static void main(String[] args) {
    var agent = AgentRuntime.builder()
        .react()
        .provider(Provider.OPENAI, System.getenv("AGENT_MODEL"), System.getenv("AGENT_API_KEY"))
        .tool(new ToolDefinition("service_status", "Read service status").mutating(false),
            (parameters, context) -> NativeTool.Output.success(Map.of("status", "ready")))
        .configure(options -> {
          options.maxThinkSteps = 12;
          options.maxSessionHistoryTurns = 24;
        })
        .build();

    Pipelogiq.worker()
        .config("pipelogiq.yml")
        .configure(worker -> agent.registerHandlers(worker.registry()))
        .run();
  }
}
```

Submit a task from a separate producer using the typed orchestrator contract. This complete class uses the same connection file; run it while `AgentWorker` is running. Set an available model and provider key on the worker. Submission may cause billable provider calls.

```java
import io.pipelogiq.sdk.Pipelogiq;
import io.pipelogiq.sdk.agent.AgentConstants;
import io.pipelogiq.sdk.agent.model.OrchestratorInput;
import io.pipelogiq.sdk.core.builders.StageOptions;
import io.pipelogiq.sdk.core.client.StageRef;
import java.time.Duration;

public final class SubmitAgent {
  public static void main(String[] args) {
    var orchestrator = StageRef.of(
        AgentConstants.ORCHESTRATOR_HANDLER_NAME, OrchestratorInput.class);
    try (var client = Pipelogiq.connect("pipelogiq.yml")) {
      var created = client.pipeline("Check service status")
          .idempotencyKey("service-status-request-001")
          .stage(orchestrator, new OrchestratorInput("Check the service", "customer-123"),
              new StageOptions().maxRetries(0))
          .send();
      var completed = client.pipelines().waitForCompletion(created.id(), Duration.ofMinutes(3));
      System.out.println(completed.status());
      System.out.println(completed.context(AgentConstants.FINAL_RESPONSE, String.class));
    }
  }
}
```

Expected outcome is a terminal status and the response in context; model wording is not deterministic. Reusing the request key reuses that pipeline. To start another conversation turn, use a new request key and the same session ID. The demo explicitly disables orchestrator retries; choose retry policies deliberately for your application. Subsequent runtime stages use their own execution policies. The [runnable submit example](../examples/src/main/java/io/pipelogiq/sdk/examples/SubmitAgentExample.java) accepts request/session/message arguments.

The retained `AgentPipeline.create(input, apiClient)` helper builds the same entry stage through the low-level API, with its compatibility retry defaults. Use it when already integrating with that API; it is not required for typed submission.

For mutations, enable `.confirmationRequired()`, configure a notification channel and supply a matching `ReplyTarget`. Confirmation does not become usable solely by enabling the flag: the approval request must be delivered successfully. See the [agent reference](../sdk-agent/README.md#modes-and-approvals) for modes, routing, schemas, policies and budgets.

`builder.observer(...)` adds observers and composes repeated calls. The existing `runtime.observer(...)` setter replaces its observer. The builder also accepts `.planner(...)`, `.policy(...)`, `.critic(...)`, `.notifications(...)`, `.sessions(...)`, `.memory(...)` and `.stores(...)`. Injected dependencies remain caller-owned.

## Conversation history and memory

A newly constructed `AgentRuntime`, including both public constructors and the builder, provides its own in-memory session and memory stores. ReAct runs with the same nonempty session ID can load the preceding run's conversation. Session TTL is two hours from the last save; reads do not refresh it. Separate runtime instances and separate worker processes do not share these default stores. Use a shared Redis or PostgreSQL backend for continuity across workers and restarts.

`maxSessionHistoryTurns` defaults to **24**. On the first think step, the runtime takes the newest configured number of stored turns, then adds the new user message before calling the planner. This is a count of history entries, not a token limit and not a limit on the current run's tool turns. Reading does not truncate the stored history in place. The responder subsequently saves the resulting conversation. The option must be positive.

Use `AgentRuntime.builder().withoutSessionHistory()` or `runtime.withoutSessionHistory()` for explicit stateless runs. This disables cross-pipeline conversation history; it does not disable per-run context or the separate memory store. With sessions enabled, `runtime.sessions().clear(sessionId)` starts a new conversation for that session.

Memory entries are recorded by the application or its native tools through `runtime.memory().store(entry)`. The runtime recalls relevant entries into its prompt; it does not automatically invent or extract long-term memories. This is word-based recall, not a vector database. Both default production runtimes and `AgentTestHarness` use in-memory stores and the same history policy. The harness remains a sequential test scheduler, not a durable server emulator.

## Shared Redis and PostgreSQL stores

Add `pipelogiq-sdk-redis` for Redis. The pair creates one shared connection pool when using `connect`; close it after all workers using it have stopped:

```java
import io.pipelogiq.sdk.agent.AgentRuntime;
import io.pipelogiq.sdk.redis.RedisAgentStores;
import io.pipelogiq.sdk.agent.llm.Provider;
import java.net.URI;

// Inside application startup; configure the provider and tools before building.
try (var stores = RedisAgentStores.connect(URI.create(System.getenv("REDIS_URL")))) {
  var agent = AgentRuntime.builder()
      .provider(Provider.OPENAI, System.getenv("AGENT_MODEL"), System.getenv("AGENT_API_KEY"))
      .react()
      .stores(stores)
      .build();
  // Start and await the worker here; stop/close it before leaving this block.
}
```

`connect(uri, sessionTtl, memoryTtl, prefix)` customizes retention and namespace. `RedisAgentStores.using(redisClient)` borrows an existing `RedisClient`; closing that pair does not close the supplied client. `stores.attachTo(agent)` is equivalent to the builder's `.stores(stores)` for an existing runtime. Do not close stores while the worker is still executing.

Add `pipelogiq-sdk-postgres` for PostgreSQL:

```java
import io.pipelogiq.sdk.postgres.PostgresAgentStores;

// dataSource is supplied and owned by your application/connection-pool container.
try (var stores = new PostgresAgentStores(dataSource)) {
  stores.ensureSchema();
  stores.attachTo(agent);
  // Start and await the worker here; stop/close it before leaving this block.
}
```

`new PostgresAgentStores(dataSource, sessionTtl, prefix)` uses the same source and namespace for both stores. A JDBC URL/user/password constructor is available for simple applications. Schema creation is explicit; applications with managed migrations may provision the equivalent tables themselves. The pair never closes a caller-owned `DataSource`; individual operations borrow and close their connections.

Both store implementations replace whole session histories on save. Serialize simultaneous conversations for the same session in your application if their updates must not overwrite each other. Configuring a store does not make concurrent session writes merge automatically.

## OpenAPI and typed native tools

For a basic specification, `AgentRuntime.builder().openApi(specUrlOrPath)` loads and registers its tool definitions. Advanced loading can be configured explicitly and bulk registered:

```java
import io.pipelogiq.sdk.agent.tools.OpenApiToolLoader;
import io.pipelogiq.sdk.agent.tools.ToolRegistry;
import java.net.http.HttpClient;

var options = new OpenApiToolLoader.Options();
options.includeOperations.add("getStock");
options.targetApiName = "inventory";
var tools = new ToolRegistry().openApi(
    "https://inventory.example/openapi.json", options, HttpClient.newHttpClient());
// Configure a matching inventory target API on AgentOptions before using these tools.
```

`ToolRegistry.registerAll(definitions)` validates duplicate names before adding any item. Importing OpenAPI does not supply the target API's credentials. Authentication and target endpoints remain worker-owned configuration.

`TypedNativeTool<T>` maps validated parameters to a record/POJO. You still declare the tool schema for the model, but the tool implementation need not parse maps:

```java
import io.pipelogiq.sdk.agent.tools.TypedNativeTool;
import io.pipelogiq.sdk.core.execution.StageContext;

public final class StockTool extends TypedNativeTool<StockTool.Input> {
  public record Input(String sku) {}

  public StockTool() { super(Input.class); }

  @Override
  protected Output executeTyped(Input input, StageContext context) {
    context.throwIfCancelled();
    return Output.success(java.util.Map.of("sku", input.sku(), "available", 12));
  }
}
```

## Typed lifecycle observations

Existing `LifecycleObserver` lambdas continue to receive event names and maps. `TypedLifecycleObserver` provides typed event callbacks and default no-op implementations, so override only the events required:

```java
import io.pipelogiq.sdk.agent.AgentLifecycleEvents;
import io.pipelogiq.sdk.agent.TypedLifecycleObserver;

public final class AuditObserver implements TypedLifecycleObserver {
  private static final System.Logger LOG = System.getLogger(AuditObserver.class.getName());

  @Override
  public void onToolExecuted(AgentLifecycleEvents.ToolExecuted event) {
    LOG.log(System.Logger.Level.INFO,
        "Tool {0}, success={1}, session={2}",
        event.toolName(), event.isSuccess(), event.sessionId());
  }

  @Override
  public void onBudgetExceeded(AgentLifecycleEvents.BudgetExceeded event) {
    LOG.log(System.Logger.Level.WARNING,
        "Agent budget reached: session={0}, estimated USD={1}",
        event.sessionId(), event.spentUsd());
  }
}
```

Register it with `.observer(new AuditObserver())`. Additional callbacks cover approval requested, session completed and critic reviewed. Ordinary observer failures do not change agent decisions; cancellation remains cancellation. Lifecycle callbacks can repeat on stage retries, so an audit destination requiring exactly-once recording needs its own deduplication policy.

## Telegram attachment and lifecycle

`TelegramAgent` binds the same bot instance to outbound notifications and inbound polling. This remains a dedicated agent-worker process; the Telegram poller is another component owned by that worker service, not a producer application. Construction and attachment make no network requests. Start polling only after the worker is ready:

```java
import io.pipelogiq.sdk.agent.telegram.TelegramAgent;
import io.pipelogiq.sdk.agent.telegram.TelegramOptions;
import io.pipelogiq.sdk.core.api.PipelogiqApiClient;
import io.pipelogiq.sdk.Pipelogiq;
import io.pipelogiq.sdk.PipelogiqConfig;

var connection = PipelogiqConfig.load("pipelogiq.yml");
var telegramOptions = new TelegramOptions(System.getenv("TELEGRAM_BOT_TOKEN"));
telegramOptions.allowedChatIds.add(123456789L);
try (var api = new PipelogiqApiClient(connection.options());
     var telegram = new TelegramAgent(telegramOptions, api).attachTo(agent);
     var worker = Pipelogiq.worker().config(connection).apiClient(api)
         .configure(runner -> agent.registerHandlers(runner.registry())).build()) {
  Thread hook = new Thread(() -> {
    try { telegram.close(); } finally { worker.close(); }
  });
  Runtime.getRuntime().addShutdownHook(hook);
  try {
    worker.start(); // Includes readiness.
    telegram.start();
    worker.awaitTermination();
  } finally {
    try { Runtime.getRuntime().removeShutdownHook(hook); }
    catch (IllegalStateException shutdownInProgress) { /* The JVM owns shutdown now. */ }
  }
}
```

The worker process supplies `agent` from the earlier setup. This advanced entry point coordinates the worker runtime and Telegram polling inside one dedicated worker service; a framework may manage both lifecycles instead. Producer applications remain separate. Closing the Telegram helper stops polling; it does not close the supplied API client. Existing notification routes are preserved when attaching Telegram. Use `TelegramAgentChannel` directly when you need custom polling integration. Telegram sessions remain scoped to the chat, including shared history inside a group chat. The SDK continues to check the pipeline, stage, chat and sender for approvals.

## Export traces and metrics through OpenTelemetry

Add the optional `pipelogiq-sdk-observability` artifact. Its production dependency is the OpenTelemetry API; your application chooses and owns the OpenTelemetry SDK and exporters. No exporter is installed implicitly. For the OTLP example below, also add these application dependencies:

```xml
<dependency>
  <groupId>com.pipelogiq</groupId>
  <artifactId>pipelogiq-sdk-observability</artifactId>
  <version>0.5.1</version>
</dependency>
<dependency>
  <groupId>io.opentelemetry</groupId>
  <artifactId>opentelemetry-sdk</artifactId>
  <version>1.66.0</version>
</dependency>
<dependency>
  <groupId>io.opentelemetry</groupId>
  <artifactId>opentelemetry-exporter-otlp</artifactId>
  <version>1.66.0</version>
</dependency>
```

This complete factory sends spans and metrics to a configured OTLP/gRPC collector. `endpoint` is the collector URL, for example `http://localhost:4317` when that collector is already running:

```java
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.exporter.otlp.metrics.OtlpGrpcMetricExporter;
import io.opentelemetry.exporter.otlp.trace.OtlpGrpcSpanExporter;
import io.opentelemetry.sdk.OpenTelemetrySdk;
import io.opentelemetry.sdk.metrics.SdkMeterProvider;
import io.opentelemetry.sdk.metrics.export.PeriodicMetricReader;
import io.opentelemetry.sdk.resources.Resource;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.export.BatchSpanProcessor;

public final class Telemetry {
  private Telemetry() {}

  public static OpenTelemetrySdk create(String endpoint) {
    var resource = Resource.getDefault().merge(Resource.create(
        Attributes.of(AttributeKey.stringKey("service.name"), "orders-agent")));
    var spans = OtlpGrpcSpanExporter.builder().setEndpoint(endpoint).build();
    var metrics = OtlpGrpcMetricExporter.builder().setEndpoint(endpoint).build();
    var traces = SdkTracerProvider.builder().setResource(resource)
        .addSpanProcessor(BatchSpanProcessor.builder(spans).build()).build();
    var meter = SdkMeterProvider.builder().setResource(resource)
        .registerMetricReader(PeriodicMetricReader.builder(metrics).build()).build();
    return OpenTelemetrySdk.builder().setTracerProvider(traces).setMeterProvider(meter).build();
  }
}
```

Attach it at application startup and close it after workers have stopped:

```java
import io.pipelogiq.sdk.agent.AgentRuntime;
import io.pipelogiq.sdk.agent.llm.Provider;
import io.pipelogiq.sdk.observability.OpenTelemetryAdapter;

try (var telemetry = Telemetry.create("http://localhost:4317")) {
  var adapter = new OpenTelemetryAdapter(telemetry);
  try (var tracing = adapter.install()) {
    var agent = AgentRuntime.builder()
        .react()
        .provider(Provider.OPENAI, System.getenv("AGENT_MODEL"), System.getenv("AGENT_API_KEY"))
        .observer(adapter.metricsObserver())
        .build();
    // Start/await/close the worker here, with agent.registerHandlers(worker.registry()).
  }
}
```

Use your existing application-owned `OpenTelemetry` instance instead when it already configures export. The adapter's installation token does not shut down that instance. `install()` explicitly selects a **process-wide** trace bridge; the newest active installation is used, and closing it restores the previous active bridge. Close the token at application shutdown. Separate OpenTelemetry providers in one JVM are not automatically selected per worker.

With the bridge installed, pipeline submission captures an active external OpenTelemetry span. `sendAsync()` captures context while constructing its request, before asynchronous HTTP work starts. Worker execution creates a real `pipelogiq.stage` child span, propagates its actual ID to nested submissions and restores the previous context when execution ends. The adapter marks failed stages as errors; exception recording includes the exception type rather than exception messages or stack traces that might contain payloads or credentials. Approval waits remain successful waiting states.

`adapter.metricsObserver()` emits real OpenTelemetry counters/histograms, including `pipelogiq.agent.tool_calls`, `approval_requests`, `budget_warnings`, `sessions_completed`, `session_tool_count` and `session_cost_usd` (all with the `pipelogiq.agent.` prefix). Its local snapshot remains available through `MetricsLifecycleObserver`. Pipeline trace installation and agent metrics registration are separate choices; both are shown above.

Application-created executor tasks still require explicit context propagation. Capture `TraceContext.current()` before scheduling and, when it is non-null, use `captured.makeCurrent()` inside a try-with-resources scope in the task; alternatively use OpenTelemetry's context wrapping API. Automatic HTTP/JDBC instrumentation and collector installation are outside this adapter. Telemetry bridge failures are isolated from pipeline outcomes. Export delivery still depends on the configured SDK, collector, sampling and network; in-memory exporter tests verify linking and instruments without claiming delivery to an external collector.
