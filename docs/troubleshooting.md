# Troubleshooting

Start with the failing layer: dependency resolution, local configuration, server authentication, worker readiness, stage execution or an optional integration. A producer submission that returns an ID has accepted durable work; it does not guarantee a worker has completed it.

Once started, a worker keeps its lifetime alive through control-plane and transport failures,
including rejected bootstrap/session authentication. Reconnection retries use a 2–30 second
exponential delay, reset after a healthy session lasts 30 seconds. Requests remain authenticated;
invalid credentials never grant access. Fix a permanent configuration error while the worker
waits, or stop it explicitly. Failures are reported through worker diagnostics. Initial facade
startup still has a bounded readiness timeout: `WorkerHandle.start()` closes resources and
throws if that timeout expires. A service manager must retry failed process startup.
Runtime/VM errors and explicit shutdown are not dependency recovery; supervise the process too.

| Symptom | Check and next action |
| --- | --- |
| Maven cannot resolve `com.pipelogiq:*:0.5.1` | Verify Maven Central (`https://repo.maven.apache.org/maven2/com/pipelogiq/`) is reachable and not blocked by a mirror/proxy, or run `./mvnw install` from a source checkout for offline environments. |
| Unsupported class version | Use Java 17 or newer. Build with JDK 17/21; confirm both `JAVA_HOME` and the runtime used by the launcher. |
| YAML not found | Paths are relative to the process working directory. Use an absolute path or `classpath:pipelogiq.yml` for a packaged resource. |
| Unknown/duplicate property or unresolved placeholder | Use the [configuration table](configuration.md). Standalone YAML accepts only `pipelogiq`; `auto-startup` belongs only to Spring. Set all required environment values before startup. |
| Environment value unexpectedly wins | Standalone precedence is defaults → file → explicit environment overrides. Spring uses its own property-source precedence. |
| API 401/403 | Check server URL, application key and application permissions. A worker-session token is not a replacement for the application's API key. Do not include keys in diagnostic logs. |
| Worker startup/readiness times out | Check API reachability first, then broker reachability for AMQP; check startup timeout and server health. Against the server's pre-built `make compose-latest-up` registry stack, RabbitMQ stays private on the `pipelogiq` Docker network — keep `transport: http` from the host, run the AMQP worker on `--network pipelogiq` (`PIPELOGIQ_API_URL=http://pipelogiq-app:8081`), or use `make compose-up` locally with `PIPELOGIQ_RABBITMQ_URL=amqp://guest:guest@localhost:5672/`. A successful local build does not start the server. |
| AMQP connected but degraded | Server-owned handler queues may not exist before first dispatch. Check registered handler names and heartbeat subscription metadata. Do not provision competing queue definitions to hide mismatches. |
| Pipeline stays pending | Ensure a live worker uses the same application and exact handler wire names. `@Stage` alone does not create a plain worker or a Spring bean. |
| Duplicate handler error | Remove overlapping `.stages`, explicit factories or Spring beans for the same wire name; name distinct contracts explicitly. |
| Handler cannot be constructed | Plain class registration needs an accessible no-argument constructor. Use a factory or Spring for constructor injection. |
| Required context error | `MISSING_REQUIRED_DATA` means absent/null; `VALIDATION_ERROR` means present but incompatible. Inspect the previous stage's returned patch and the JSON DTO shape. |
| Wait timed out but pipeline keeps running | Completion waits are local. Inspect the pipeline; call `client.pipelines().cancel(id)` only when server-side cancellation is intended. |
| Future fails or API returns HTTP error | Inspect the underlying failure / `ApiException.statusCode()` and optional `retryAfter()`. A transport failure is different from a typed pipeline with `FAILED` status. |
| External action happened twice | Delivery is at least once. Use a stable business-action or pipeline/stage key in the external system. Execution IDs change across retries. |
| Shutdown returns while custom code is still active | Honor `context.throwIfCancelled()`, interruption and bounded I/O. Java cannot safely terminate arbitrary uncooperative handler code. |
| Headless Spring process exits after bootstrap | Set `spring.main.keep-alive: true`; the standalone non-web application needs a process lifetime owner. A web server normally supplies one. |
| Spring client exists but no worker starts | Register `StageHandler` beans and check `pipelogiq.auto-startup`. Producer-only applications intentionally have no worker. |
| Spring scoped dependency fails outside execution | The invocation scope is active only while a stage executes. Do not resolve those beans during unrelated startup/request work. |
| Agent forgets history after restart or on another worker | Defaults are process-local. Configure shared Redis/PostgreSQL and reuse the same session ID. |
| Concurrent agent conversations lose turns | Stores replace whole session histories. Serialize runs for the same session if updates must not overwrite one another. |
| Agent mutation does not proceed | Check confirmation delivery and explicit approval, then policy/critic/budget decisions. Enabling confirmation without a notification route is incomplete configuration. |
| OpenAPI tool import fails | Review [supported schemas](../sdk-agent/README.md#http-tools-and-openapi). Unsupported unions/external refs/form bodies need an explicitly defined custom tool. |
| Telegram receives no work | Start the channel after worker readiness, configure allowed chats and provider/tools, inspect polling failures. Construction does not start polling. |
| No traces or exported metrics | Install the OpenTelemetry bridge, register the agent metric observer separately, and configure an SDK/exporter/collector. The adapter does not install an exporter. |
| Tests report skips | Infrastructure-gated tests need Lab configuration. Use strict [live verification](testing.md#live-lab-and-cross-language-checks); do not count skips as passes. |

## Useful diagnostics

Use worker name/environment, pipeline/stage IDs, status, attempt, stable error code and trace ID to correlate events. `StageContext.logInfo/logWarning/logError` attaches logs to execution; `client.log(...)` writes application logs. Record raw API bodies or full context only when your application's data-handling policy permits them.

Stage execution also emits JSON messages through `System.Logger` named `io.pipelogiq.sdk.diagnostics` and retains the same messages in stage logs. Events `stage.started`, `stage.completed`, `stage.failed`, and `stage.cancelled` carry `traceId`, `spanId`, `pipelineId`, `stageId`, `executionId`, `attempt`, and `handler`; terminal events include `durationMs` and failures include `errorCode`. Configure the host's logging adapter to retain this logger and these fields. A cancellation may appear only in host logs when the stage result is not published.

The same logger records runner control-plane/transport failures, lease acquisition and renewal failures, lost leases, result-report failures/exhaustion, and acknowledgement failures as `worker.*` events. These are host logs: a result may already be sent or may never reach the server. Stage correlation is included when available; failures before stage acquisition can only use incoming dispatch metadata, and bootstrap/heartbeat failures have no stage IDs. Result-report diagnostics never modify the result payload between retries. Transient errors swallowed inside an individual transport's polling loop are outside this runner-level instrumentation.

Exception diagnostics contain class names, sanitized `errorMessage`/`causeMessages`, and bounded source locations (up to six causes and eight frames per cause). Credentials, emails, explicit payload fields and Jackson input excerpts are masked. Raw request/response bodies, tool arguments, answers and model reasoning are excluded from diagnostic metadata. Recognized database and SDK HTTP exceptions add `sqlState`/`sqlVendorCode` or `httpStatus`. Agent errors add an `agent.error` event with a fixed `reason`, such as `MISSING_ACTION`, `UNKNOWN_ACTION`, or `PROVIDER_HTTP_ERROR`. Parser errors include allowlisted `diagnosticDetails`: returned symbolic action/tool, allowed actions, structural preview, provider/model, request ID and finish reason when available. HTTP errors include sanitized provider code/type/message. Optional [decision recovery](../sdk-agent/README.md#tool-availability-and-decision-recovery) is configured separately; older failures cannot be reconstructed from new instrumentation.

The existing `LifecycleObserver` event maps also include execution correlation IDs. Their business-event payloads can still contain application data, so select an explicit field allowlist when forwarding them to logs. Typed observers remain compatible and ignore the additional correlation fields.

Sensitive-context metadata does not redact text that application code deliberately copies into a log message. Provider keys, Telegram tokens, Redis credentials and publishing keys do not belong in tracked YAML or report output.

For schedule issues, inspect `client.schedules().get(name)` and `.history(name)`: configured zone, next run, health, outcome and skipped-run reasons explain more than the producer's submission time. Cron runs on the server, so keeping a producer process alive is unnecessary.

When reporting a bug, include the SDK/JDK/server versions, selected transport, minimal stage contract, sanitized configuration keys, pipeline/stage/error identifiers and the failing test or API operation. Identify whether the issue occurs with a fixture, local Lab or external provider; those are different evidence levels.
