# Pipelogiq Java SDK

Java 17+ SDK for the same Pipelogiq API, execution protocol and storage formats as the .NET SDK. Release version: `0.5.0`. Packages are built and installed locally; Maven Central publication has not been performed.

| Maven artifact (`io.pipelogiq`) | Purpose |
| --- | --- |
| `pipelogiq-sdk-core` | API client, pipeline/event/log/schedule builders, handlers and execution contracts |
| `pipelogiq-sdk-http` | HTTP workers with long polling, execution leases and result-before-ack ordering |
| `pipelogiq-sdk-amqp` | RabbitMQ workers with publisher confirms, mandatory routing and lease fencing |
| `pipelogiq-sdk-agent` | Plan/execute and ReAct, tools, providers, approvals, critic, budgets, notifications and Telegram |
| `pipelogiq-sdk-redis` | Redis session and memory stores |
| `pipelogiq-sdk-postgres` | PostgreSQL session and memory stores |
| `pipelogiq-sdk-testing` | Deterministic planner and agent test harness |

## Build and use locally

Install JDK 17 or newer and set `JAVA_HOME`. Maven 3.9.16 is pinned by the wrapper. On this development machine the wrapper also discovers the Homebrew JDK 21.

```sh
./mvnw verify
./mvnw install
```

`install` only writes the local Maven repository. It does not publish anything. Unit and local HTTP fixture tests run without credentials; real Lab tests are explicitly gated on their environment variables. Use the Lab command below for real infrastructure coverage.

```xml
<dependency>
  <groupId>io.pipelogiq</groupId>
  <artifactId>pipelogiq-sdk-http</artifactId>
  <version>0.5.0</version>
</dependency>
```

Gradle consumers can use `mavenLocal()` and `implementation("io.pipelogiq:pipelogiq-sdk-http:0.5.0")` after local installation.

For version and repository checks, an upload-free release preview, and protected manual Central staging, see [preparing the 0.5.0 release](docs/releasing.md). Namespace verification, signing credentials and GitHub environment protection remain external setup steps.

## Create a pipeline

```java
var options = PipelogiqOptions.builder()
    .apiUrl("http://localhost:8081")
    .apiKey(System.getenv("PIPELOGIQ_API_KEY"))
    .workerName("orders-java")
    .maxConcurrency(4)
    .build();

record Order(String orderId, BigDecimal amount) {}

try (var pipeline = PipelineBuilder.create("Process order", options)
    .withIdempotencyKey("order-123")
    .addLabel("service", "orders")
    .addContextItem("tenantId", "demo")
    .withAction("Validate", "ValidateOrder", new Order("123", new BigDecimal("42.50")),
        new StageOptions().maxRetries(2).retryInterval(5).backoff("exponential"))
    .asEvent("Record", "OrderRecorded")) {
  long id = pipeline.send().path("id").asLong();
}
```

`sendAsync()` returns `CompletableFuture<JsonNode>`. The API returns Jackson JSON trees so additive server fields remain accessible. Input can be a record, POJO, map, list or string. Builders serialize an input string as a JSON string; the lower-level API accepts an already serialized `input` string, matching the .NET wire mapper. `build()` returns a deep snapshot.

Labels classify and filter pipelines and feed server policies. Context carries data between stages and can be changed or removed. Java exposes `addLabel`, `addContextItem` and `addSensitiveContextItem`; it has no `keyword`/`withKeyword` API. Existing wire fields `pipelineKeywords` and `keywords` remain for server compatibility. Do not store secrets in labels. Sensitive context reaches authorized workers unchanged and is redacted from public server output.

## Register workers

```java
final class ValidateOrder implements StageHandler<Order> {
  @Override
  public StageResult execute(Order order, StageContext context) {
    context.throwIfCancelled();
    if (order.amount().signum() <= 0) {
      return StageResult.validationError("Amount must be positive");
    }
    context.put("validatedOrder", order.orderId());
    context.remove("temporaryValue");
    context.logInfo("Order validated");
    return StageResult.success("Validated");
  }
}

try (var worker = new HttpPipelineRunner(options)) {
  worker.register("ValidateOrder", Order.class, ValidateOrder::new);
  worker.registerInstance("OrderRecorded", Void.class,
      (unused, context) -> StageResult.success("Recorded"));
  var lifetime = worker.start();
  worker.awaitReady(Duration.ofSeconds(30));
  // Submit pipelines here; register all handlers before start().
  lifetime.join();
}
```

Use `AmqpPipelineRunner` with the same registrations for RabbitMQ. Connection settings normally come from worker bootstrap; `rabbitMqUrl` is an explicit override for local/docker networking.

The factory passed to `register` creates one handler per execution attempt. A handler implementing `AutoCloseable` is closed after that invocation finishes. `registerInstance` keeps a caller-owned, possibly concurrent singleton. Inject dependencies through the factory or constructor; Spring is optional. `start()` returns the lifetime future; it does not mean the worker is ready. `awaitReady` waits for transport setup and the first successful online heartbeat. With AMQP it may return while the worker is `degraded`: server-owned handler queues can appear only after the first dispatch, and missing subscriptions are retried automatically.

`stop(grace)` stops intake and waits for in-flight work. Cancellation is cooperative through `StageContext` and thread interruption. Java cannot safely kill an arbitrary blocked user thread; handlers must use bounded I/O and honor cancellation. A late result after lease loss is suppressed. Delivery is at least once. `context.idempotencyKey()` is the optional pipeline key, shared by every stage; it is not a unique stage-operation key. Deduplicate external side effects with a business-action key or a suitably namespaced `pipelineId + stageId`, which remains stable across retries. `executionId` identifies one execution delivery and changes for a new retry attempt.

## Cron, interval and one-shot schedules

```java
try (var schedule = ScheduleBuilder.create("weekday-orders", options)
    .cron("0 9 * * 1-5", "Europe/Tallinn")
    .overlapPolicy("Skip")
    .catchup("One", null)
    .jitter(Duration.ofSeconds(15))
    .withAction("Reconcile", "ReconcileOrders", Map.of("date", "{{scheduledFor}}"))) {
  schedule.apply();
}
```

Alternatively use `.every(Duration.ofMinutes(10))` or `.runOnceAt(Instant.now().plusSeconds(60))`. Cron uses the server's five-field syntax and IANA time zones, not Quartz's seconds field. The server also supports descriptors such as `@daily`. DST follows the configured zone; choose UTC if you do not want local-time transitions. Intervals are whole seconds, minimum 10. A one-shot schedule archives after firing.

`apply()` upserts by application-scoped name, case-insensitively. Reapplying an unchanged definition does not move its cursor or increment the version. Credentials, request idempotency and trace context are excluded from stored definitions. The API supports list/get/history, pause/resume/archive and manual trigger. Manual triggers do not advance the normal cursor. Automatic ticks require an online worker.

## Agent runtime

```java
var agent = new AgentOptions().react();
agent.provider = Provider.OPENAI;
agent.model = System.getenv("AGENT_MODEL");
agent.apiKey = System.getenv("AGENT_API_KEY");

var tools = new ToolRegistry().register(
    new ToolDefinition("service_status", "Read service status").mutating(false),
    (parameters, context) -> NativeTool.Output.success(Map.of("status", "ready")));
var runtime = new AgentRuntime(agent, tools);
runtime.registerHandlers(worker.registry()); // before worker.start()

try (var pipeline = AgentPipeline.create(
    new OrchestratorInput("Check service status", "session-123"), options)) {
  pipeline.send();
}
```

The production adapters support Anthropic, OpenAI and Ollama, routing by step, native provider tool calls, usage accounting and critic decisions. HTTP tools support registered target APIs, authentication, parameter validation and result references; OpenAPI JSON/YAML can create tool definitions. Credentials and base URLs belong to worker configuration, not model-provided run overrides.

For mutations enable confirmation, configure a notification channel and supply `ReplyTarget`. Resume the waiting stage with `api.resumeStage(stageId, true, null)` or reject it with an explicit reason. Telegram adapters bind callbacks to the pending pipeline/stage and expected chat/user. The final approved mutation batch goes to response synthesis, matching .NET behavior.

Budget limits are per-run soft limits based on reported usage and estimated prices. They cannot prevent a provider call from crossing a limit or replace provider billing caps. Configure prices for your model contract. Unknown-model estimates and rounding are documented in the parity matrix. Critic fail-open behavior is configurable; set `criticFailOpen=false` where review is required.

## Test against SDK Lab

With the adjacent `pipelogiq-sdk-lab` environment already running:

```sh
python3 scripts/run-lab.py --repeat 2
python3 scripts/cross-language-stores.py
python3 scripts/verify-packages.py
```

The script reads the local Lab credential file privately. It exercises real API, scheduler, RabbitMQ, Redis and PostgreSQL. Provider and Telegram tests use local protocol fixtures and deterministic planners; no live paid providers or real Telegram messages are used by these commands. Cross-language tests write with the actual .NET SDK, read and update with Java, and read back with .NET.

`verify-packages.py` builds the seven binary/source artifacts into an isolated local Maven repository, then tests an independent consumer that has no project references. The cross-language command also requires the sibling .NET SDK sources and a .NET 8 runtime/SDK; pass `--dotnet /path/to/dotnet` if needed. Aggregate API documentation can be generated with `./mvnw -DskipTests javadoc:aggregate`.

The test harness executes production agent handlers, including context serialization and appended stages. It does not simulate durable server retries, parallel scheduling or transport failures; those are covered by runtime and live tests.

See [feature parity](docs/parity.md), [Java/.NET differences](docs/java-dotnet-differences.md), [0.5.0 release verification](docs/release-0.5.0.md), [changelog](CHANGELOG.md) and [historical preview validation](docs/validation.md). Compilable examples are under `examples/src/main/java`.
