# Agent SDK reference (`com.pipelogiq:pipelogiq-sdk-agent`)

Artifact: **`com.pipelogiq:pipelogiq-sdk-agent:0.5.1`** on [Maven Central](https://central.sonatype.com/artifact/com.pipelogiq/pipelogiq-sdk-agent). Add it alongside the [default SDK facade](../sdk-runtime/README.md). Documented minimum server: `v0.5.0` with migrations; tested with Community server `v0.5.2`. Licensed under the [MIT License](../LICENSE).

```xml
<dependency>
  <groupId>com.pipelogiq</groupId>
  <artifactId>pipelogiq-sdk-agent</artifactId>
  <version>0.5.1</version>
</dependency>
```

The runtime is independent of Spring and registers the same six wire handlers as .NET: orchestrator, thinker, tool, confirmation, critic and responder.

```java
var agent = AgentRuntime.builder()
    .react()
    .provider(Provider.OPENAI, System.getenv("AGENT_MODEL"), System.getenv("AGENT_API_KEY"))
    .tool(new ToolDefinition("service_status", "Read service status").mutating(false),
        (params, ctx) -> NativeTool.Output.success(Map.of("status", "ready")))
    .build();

Pipelogiq.worker()
    .config("pipelogiq.yml")
    .configure(worker -> agent.registerHandlers(worker.registry()))
    .run();
```

Start with the [complete agent worker](../docs/advanced-runtime.md#agent-construction), [provider-backed examples](../examples/README.md) or [offline deterministic example](../examples/src/main/java/io/pipelogiq/sdk/examples/AgentHarnessExample.java). The worker owns the agent configuration, credentials, tools and stores. A producer submits `OrchestratorInput`; the runtime adds subsequent stages, validates parameters, executes tools, persists context and produces the final answer.

## Construction and configuration

Prefer `AgentRuntime.builder()` with `.react()`, `.provider(...)`, `.tool(...)`, `.configure(...)` and `.build()`. Register once through `worker.configure(runner -> agent.registerHandlers(runner.registry()))` before startup. The lower-level constructors accepting `AgentOptions`, `Planner` and `ToolRegistry` remain available.

| `AgentOptions` setting | Default / role |
| --- | --- |
| `useReActMode` | `false` (plan-and-execute); `.react()` enables the iterative loop |
| `requireConfirmationForMutations` | `false`; `.confirmationRequired()` enables explicit mutation approval |
| `provider`, `model` | Anthropic / `claude-opus-4-6` in this source version; configure an available provider/model explicitly |
| `apiKey`, `apiBaseUrl`, `providers` | Worker-owned provider credentials/endpoints |
| `openaiReasoningEffort` | Unset; optional OpenAI-only `reasoning_effort` request value |
| `routes` | Optional per-step provider/model routing |
| `requestTimeout`, `toolTimeout` | Five minutes / 100 seconds |
| `maxThinkSteps`, `maxConsecutiveToolFailures` | 20 / 3 |
| `maxSessionHistoryTurns` | 24 preceding history entries loaded for a new ReAct run |
| `maxOutputTokens` | 4096; OpenAI `max_completion_tokens`, Anthropic `max_tokens` |
| `strictThinkProtocol`, `maxResponseFormatRetries` | `false`, 0; opt-in strict decision validation and bounded durable repair |
| `maxInputTokensPerRun`, `maxCostUsdPerRun` | Unset; optional per-pipeline budgets |
| `criticMode`, `criticFailOpen`, `maxCriticRejections` | `OFF`, `true`, 2 |
| `enablePromptCaching`, `progressEnabled` | Both `true` |
| `systemPrompt`, `contextInjectionKeys` | Optional prompt configuration |
| `targetApis`, `prices` | Worker-owned tool endpoints/authentication and cost estimates |

Configure before starting workers. Builder `.observer(...)` composes repeated observers; runtime `.observer(...)` replaces its observer. Injected stores, planners, notification services and external clients stay caller-owned. Validate provider model availability for your account separately; the source defaults are not a live model catalog or pricing recommendation.

## Modes and approvals

Plan-and-execute preserves tool order. Each contiguous group of mutations receives its own confirmation stage when confirmation is enabled. ReAct runs one model decision at a time, retains tool results/history in pipeline context and appends follow-up stages together with the current result. Tool domain errors become input to a later think decision; bounded repeated failures, exhausted budgets and configured critic rejection limits terminate the run with classified errors.

Confirmation needs all three pieces: `.confirmationRequired()`, a working `NotificationRouter` channel and a matching `ReplyTarget` in the submitted input. Successful delivery enters `WaitingForApproval`. Delivery failure records `agent:pendingNotification` and returns a failed stage, so the mutation is not silently approved. A custom channel implements `NotificationChannel`; return normally only after your delivery operation succeeds.

Resume a waiting stage with typed `client.stages().approve(stageId)` or `.reject(stageId, reason)`, or the lower-level `PipelogiqApiClient.resumeStage`. Rejection requires a reason. Approved mutations use the stored original tool names/parameters; approval does not ask the planner to generate different actions. The server validates whether the current stage can resume.

The final response is always retained in `agent:finalResponse`, including when no outbound channel is configured or final delivery fails. The API is therefore a result-retrieval path independent of notification delivery. Approval notifications and final-response notifications have different failure consequences.

## Tool availability and decision recovery

Use `runtime.toolAvailability((tool, context) -> ...)` or the same builder method to expose only tools applicable to the current workflow state. The callback must be side-effect-free: it runs when building planner requests and again before scheduling/executing a proposed tool. Default behavior keeps every registered tool available. `ToolPolicy` remains a separate execution check with the actual validated parameters; discovery never invokes it with placeholder parameters. A stale unavailable proposal is rejected and fed back to Think without executing it.

Set `options.strictThinkProtocol = true` and `options.maxResponseFormatRetries = 2` to reject malformed decisions and schedule at most two repair attempts per run. Repair feedback contains the required protocol, never the raw rejected output. Repairs also consume the normal think-step and usage budgets; exhaustion produces `LLM_RESPONSE_FORMAT_ERROR`. No unknown action is silently mapped to a supported action. Defaults retain legacy answer-only formats and fail-fast handling. OpenAI strict Think uses JSON mode plus local shape validation; this is not a provider-enforced JSON Schema contract.

Current user instructions are inserted once before tool results and feedback. Complete OpenAI tool-call/result pairs use native assistant/tool messages with matching IDs; legacy complete pairs receive stable IDs, while orphaned or unexecuted history stays textual. Critic and repair feedback remain after the actions/results they address. Optional provider IDs live inside the existing opaque `rawDecisionJson` field, without changing shared `ToolCall` or `ConversationTurn` storage shapes.

## HTTP tools and OpenAPI

Tool definitions describe path/query/body parameters, required fields, enums, formats, examples, nested objects/arrays, HTTP method and mutation status. Validation/coercion precede `ToolPolicy`; a registered native implementation takes precedence over HTTP execution. Mark mutations deliberately and constrain them with application policy.

This fragment belongs inside worker startup before runtime construction. `configuration` is an `AgentOptions`; `tools` is a `ToolRegistry`:

```java
import io.pipelogiq.sdk.agent.tools.AuthHeader;
import io.pipelogiq.sdk.agent.tools.TargetApi;
import io.pipelogiq.sdk.agent.tools.ToolDefinition;
import io.pipelogiq.sdk.agent.tools.ToolParam;

var target = new TargetApi("inventory", "https://inventory.example/api")
    .auth(AuthHeader.contextBearer("accessToken"));
configuration.targetApis.put("inventory", target);
var tool = new ToolDefinition("getStock", "Get stock for one item")
    .http("GET", "/stock/{sku}")
    .target("inventory")
    .mutating(false)
    .param("sku", new ToolParam("path", "string", true));
tool.headerTemplates.put("X-Tenant", "{{context:tenantId}}");
tools.register(tool);
```

The submitted pipeline must supply the expected tenant/token context through your application's authenticated producer flow. A named target does not inherit credentials from the legacy default target. Redirects are disabled by default. Missing template references fail instead of turning a missing secret into an empty value.

`{{ref:resultKey.path[0].value}}` references preceding tool results, including nested parameters. Header templates also support `{{context:key}}` and `{{payload:key}}`. These are tool-runtime templates, distinct from YAML `${ENVIRONMENT}` placeholders.

`AgentRuntime.builder().openApi(specUrlOrPath)` loads and bulk-registers definitions. `ToolRegistry.openApi(...)` and `OpenApiToolLoader.Options` support advanced imports. `registerAll` validates duplicate names before adding any definition. Loading a specification does not configure the target API's credentials.

| Supported | Requires a custom tool |
| --- | --- |
| OpenAPI 3.x / Swagger 2 JSON and YAML | External `$ref` |
| Local `$ref`, `allOf`, nested object/array parameters | `oneOf` / `anyOf` unions |
| Path-level parameters with operation override | Multipart/form bodies |
| JSON request/response examples | Non-object request body |
| Include/exclude operations, tags and path prefixes | Unsupported schema constructs rejected by the loader |
| Spec-fetch headers, target mapping and maximum example depth | Application-specific endpoint/auth semantics not described by the spec |

For native tools use `NativeTool` or `TypedNativeTool<T>`; the [typed tool recipe](../docs/advanced-runtime.md#openapi-and-typed-native-tools) maps validated fields into a Java record while retaining an explicit schema for the model. Long-running tools must honor `context.throwIfCancelled()` and bounded I/O. Provider/HTTP-tool requests are tied to stage cancellation.

## Providers, routing and attachments

The built-in `LlmPlanner` supports Anthropic Messages, OpenAI Chat Completions and Ollama Chat, including native tool calls. Worker-owned `Map<Provider, Connection>` supplies per-provider endpoints/credentials. `Map<Step, Route>` can choose models for `PLAN`, `THINK`, `SYNTHESIZE` and `CRITIC`.

For example, inside `builder.configure(options -> { ... })`:

```java
import io.pipelogiq.sdk.agent.llm.Connection;
import io.pipelogiq.sdk.agent.llm.Provider;
import io.pipelogiq.sdk.agent.llm.Route;
import io.pipelogiq.sdk.agent.llm.Step;

options.providers.put(Provider.OPENAI,
    new Connection(System.getenv("OPENAI_API_KEY"), null));
options.routes.put(Step.THINK, new Route(Provider.OPENAI, System.getenv("THINK_MODEL")));
```

`options.openaiReasoningEffort` sends an explicitly configured nonblank value only when the resolved route is OpenAI. Null/blank leaves the provider default unchanged. The documented values are `none`, `minimal`, `low`, `medium`, `high`, `xhigh`, and `max`; accepted values depend on the selected model. Validation checks a short lowercase identifier rather than freezing a provider/model capability matrix. This option applies to all OpenAI steps for that runtime, including critic; separate runtimes can configure different efforts. The SDK does not select a model or effort implicitly. Check the [OpenAI Chat Completions reference](https://developers.openai.com/api/reference/resources/chat/subresources/completions/methods/create) for current compatibility.

`RunOverrides` carries run-safe mode/routing hints, not API keys or arbitrary provider connection ownership. Configure all requested provider connections on the worker. A custom `Planner` can integrate another service through the agent interface; no universal provider gateway is configured implicitly.

Anthropic handles images and documents, OpenAI images, and Ollama images. Audio requires transcription before model submission; Telegram exposes a transcription hook. Unsupported attachment categories are rejected before an HTTP request. Stateless think requests include current attachments each time. Supported request serialization does not establish a particular model's real vision quality or account permissions.

## Critic, usage and budgets

Critic modes are `OFF`, `FINAL`, `MUTATING` and `EVERY_STEP`. Rejection feeds back into the thinker and is bounded by `maxCriticRejections`. `criticFailOpen=true` matches the .NET compatibility default; set it to `false` when critic failure must block an unaccepted proposal. Choose the critic route/connection and rubric on the worker.

Usage counts input/output/cache-write/cache-read separately (including rejected Think/critic completions when the provider supplied usage), aggregates by model and persists `agent:session:usageSummary`. Structured stage output contains raw output, LLM operation, call usage and cumulative session usage. Despite the historical context-key spelling, budgets are per pipeline run, not a permanent session spending account.

Prices are estimates from the compatibility table, not automatically refreshed provider billing. Override `prices` with worker-owned `AgentOptions.Price` values per million tokens when needed. Unknown model estimates use the documented compatibility fallback; inspect the [parity inventory](../docs/parity.md#agent-public-capabilities) for the exact rule. Anthropic uncached and cached input are separate contributions.

Budgets are soft: checks occur before calls and at completion, so one request can exceed a limit. A budget warning is sent once. Use provider/account-side controls when you need a hard billing cap. Progress messages and token/cost accounting do not require application code to implement the reasoning loop manually.

## Sessions, memory, Telegram and telemetry

Every runtime has per-instance in-memory session and memory stores by default. Same-session ReAct runs can reuse history; the first think loads at most 24 preceding entries by default. Session TTL is two hours from the last save; loads do not refresh it. `withoutSessionHistory()` makes stateless intent explicit. Memory writes come from the application/tools; runtime recall is word-based, not automatic memory extraction or vector search.

Use [Redis/PostgreSQL pairs](../docs/advanced-runtime.md#shared-redis-and-postgresql-stores) for shared persistence. Both replace whole histories on save, so simultaneous runs for one session require application coordination. Interoperable storage is not an automatic concurrent merge.

[`TelegramAgent`](../docs/advanced-runtime.md#telegram-attachment-and-lifecycle) attaches one bot to inbound/outbound routes. Construction is network-idle; explicitly start polling after worker readiness and close it at shutdown. Supported inputs include text, photos, documents and voice/audio with a transcriber; controls include allowed chats and maximum file size. Commands include `/help`, `/approve pipelineId:stageId`, and `/reject pipelineId:stageId reason`.

Telegram creates idempotent pipelines from chat/message identity. Approval checks the current pipeline/stage, waiting state, handler, reply route, chat and sender. Group-chat sessions share history within the chat. Enabling a real bot is an external integration; fixture tests do not send real messages.

[`TypedLifecycleObserver`](../docs/advanced-runtime.md#typed-lifecycle-observations) covers tools, approvals, completed sessions, budgets and critic reviews. Existing event-name/map callbacks and composition remain supported. Observer failures do not change decisions; cancellation still propagates. Retries can repeat events, so an external audit sink may need deduplication.

`MetricsLifecycleObserver` provides thread-safe local totals and a pluggable counter/histogram sink. Add the [OpenTelemetry module](../sdk-observability/README.md) for real instruments and tracing, then configure your application exporter separately.

## Verification

[Agent tests](../docs/testing.md#test-agent-decisions-without-a-provider) exercise production handlers with a scripted planner. Provider/Telegram tests make real requests to local controlled HTTP peers. Live Lab tests cover server-backed orchestration and approvals. These layers do not establish paid account access, current model pricing, response quality or real Telegram delivery. Keep those claims separate when validating an application.
