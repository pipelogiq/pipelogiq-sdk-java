# Pipelines and typed operations

Use one application-owned `PipelogiqClient` for pipeline creation and management. `Pipelogiq.connect("pipelogiq.yml")` constructs it from [connection configuration](configuration.md); Spring can inject the same client type. Drafts returned by `pipeline`, `schedule`, `event` and `log` borrow that client and do not need closing.

This guide builds on the `Order`, `ValidateOrder` and `RecordOrder` classes in [getting started](getting-started.md). Place recipe statements inside an application method with an open client. Imports are listed where an additional type is needed.

## Submit typed work

```java
import io.pipelogiq.sdk.Pipelogiq;
import java.math.BigDecimal;

try (var client = Pipelogiq.connect("pipelogiq.yml")) {
  var pipeline = client.pipeline("Process order")
      .idempotencyKey("order-123")
      .label("source", "checkout")
      .context("tenantId", "tenant-1")
      .stage(ValidateOrder.class, new Order("123", new BigDecimal("42.50")))
      .stage(RecordOrder.class)
      .send();
  System.out.println(pipeline.id());
}
```

`sendAsync()` returns `CompletableFuture<PipelineResponse>`. Keep the client open until asynchronous operations finish. The class overload infers the input contract, including inherited and parameterized handlers, and uses `@Stage` for the wire name. A stage with an explicit display name uses `.stage("Validate checkout order", ValidateOrder.class, order)`; its handler name still comes from the annotation.

`PipelineResponse` exposes `id()`, `name()`, `status()`, `statusName()`, `isTerminal()`, `wasExisting()`, `idempotencyKey()`, timestamps, `stages()`, `labels()` and typed `context(key, Class)`. Stage responses expose input, output, status, attempts and error classification. Unknown server status names map to `UNKNOWN`, while `statusName()` preserves the original string. `raw()` returns a defensive JSON copy for additive server fields.

## Share contracts between producer and worker

A producer does not need a dependency on the worker implementation. Put DTOs and stage references in a small shared contract module:

```java
package example;

import io.pipelogiq.sdk.core.client.StageRef;

public final class OrderStages {
  private OrderStages() {}
  public static final StageRef<Order> VALIDATE = StageRef.of("ValidateOrder", Order.class);
  public static final StageRef<Void> RECORD = StageRef.noInput("RecordOrder");
}
```

Inside the producer method:

```java
var created = client.pipeline("Process order")
    .stage(OrderStages.VALIDATE, order)
    .stage(OrderStages.RECORD)
    .send();
```

The worker registers the actual classes from the first example. Wire names and JSON DTO structure must match. `StageRef` gives Java callers typed inputs; it does not remotely register a handler. Parameterized contracts use Jackson's type token:

```java
import com.fasterxml.jackson.core.type.TypeReference;
import io.pipelogiq.sdk.core.client.StageRef;
import java.util.List;

var batch = StageRef.of("ValidateOrders", new TypeReference<List<Order>>() {});
// Requires a worker registered under ValidateOrders with StageHandler<List<Order>>.
var created = client.pipeline("Batch validation").stage(batch, List.of(order)).send();
```

Use ordinary Java values as input, including a `String` for a string input. Typed drafts serialize values themselves. Legacy low-level builder overloads can accept pre-serialized wire strings; do not copy that convention into the typed API.

## Idempotency and side effects

`.idempotencyKey("order-123")` identifies one logical pipeline creation in an application. Repeating the same intended request returns the existing operation according to the server's idempotency contract; look up its result with `client.pipelines().getByIdempotencyKey(key)`. Use a different key for a genuinely different operation. Treat a conflicting reuse as an application error, not as permission to silently duplicate work.

Pipeline creation idempotency does not make an external payment, email or database write exactly once. Worker delivery is at least once. Deduplicate each external business action with its own stable key, or use a pipeline/stage identity when that matches the intended action. `StageContext.executionId()` identifies an attempt and can change on retry, so it is unsuitable as the sole key for deduplicating repeated attempts.

## Pass data through context

Labels classify pipelines for searching and diagnostics. Context carries execution data between stages. There are no Java `keyword`/`withKeyword` aliases; old field names remain only in the compatible wire format.

Creation methods are `.context(key, value)` and `.sensitiveContext(key, value)`. Inside a handler:

```java
// Inside execute(..., StageContext context); Order is the shared record.
Order required = context.require("validatedOrder", Order.class);
String optional = context.get("externalReference", String.class);
context.put("recorded", true);
context.putSensitive("accessToken", tokenFromYourCredentialService);
context.remove("temporaryValue");
context.logInfo("Order processed");
```

The token in this fragment is supplied by your application; avoid storing credentials unless later stages actually need them. Sensitivity metadata is preserved, but a sensitive value is still usable execution data, not an isolated secret vault. Do not print it in logs.

`require` classifies absent/null data as `MISSING_REQUIRED_DATA` and incompatible present data as `VALIDATION_ERROR`. `get` permits absence. Both also accept `TypeReference<T>` for generic DTOs. Context keys are case-insensitive. Changes become patches returned with the stage result; `remove` sends an explicit deletion. Unhandled exceptions do not publish partial context mutations. Explicitly returned results, including failures, can intentionally carry context changes.

Use `context.pipelogiq()` for a shared typed client inside worker-managed execution, for example to create an independent child pipeline. Creating that child through the API is a separate operation; use a stable idempotency key. A bare context constructed in a unit test has no client unless you supply one.

## Classify failures and configure retries

Return a result describing the business outcome. The server applies retry policy; handlers do not need to implement their own durable retry loop.

| Result helper | Meaning |
| --- | --- |
| `success()` / `success(message)` | Completed successfully |
| `validationError`, `businessRejected`, `invalidState`, `missingRequiredData` | Terminal classified failure |
| `upstreamError`, `timeout`, `rateLimitExceeded`, `transportUnavailable` | Retryable classified failure |
| `terminalError(message, code)` / `retryableError(message, code)` | Explicit application code and retryability |
| `failure(message)` | Failure whose retryability is left to server classification |
| `waitingForApproval(message)` | Successful waiting state; an explicit approval decision is still required |

Use a stable machine code for retry policy and a concise non-sensitive message for diagnostics. Uncaught exceptions are classified and sanitized by the worker; do not depend on an exception message becoming stage output.

```java
import io.pipelogiq.sdk.core.builders.StageOptions;
import io.pipelogiq.sdk.core.client.Backoff;
import java.time.Duration;

var retries = new StageOptions()
    .maxRetries(3)
    .retryInterval(Duration.ofSeconds(5))
    .backoff(Backoff.EXPONENTIAL)
    .maxRetryInterval(Duration.ofMinutes(1))
    .jitter(true)
    .timeout(Duration.ofSeconds(30))
    .retryOnErrorCodes("UPSTREAM_ERROR", "RATE_LIMIT_EXCEEDED");
var created = client.pipeline("Process order")
    .stage(ValidateOrder.class, order, retries)
    .stage(RecordOrder.class)
    .send();
```

Here the policy illustrates submission; validation failures remain terminal. In a real workflow apply retry settings to the stage that performs the fallible upstream operation. Unset fields retain server defaults. Retry intervals accept nonnegative whole seconds; timeout requires positive whole seconds. Values must fit the wire integer range.

Additional `StageOptions` methods are `runNextIfFailed`, `dependsOn`, `runInParallelWith`, `failIfOutputEmpty`, `notifyOnFailure` and `runAsUser`. Dependency/parallel references use the submitted stage names. These are server policies, not Java thread instructions. Use explicit names when a handler occurs more than once, and test the business graph against the server.

Handlers should call `context.throwIfCancelled()` during long work and use bounded I/O. A timeout cannot safely terminate arbitrary Java code; ignoring cancellation may allow an external side effect after the worker stops accepting its result. See [worker cancellation](workers.md#shutdown-and-cancellation).

## Manage running pipelines

These recipes run inside a method with an open `client` and an existing positive `pipelineId`/`stageId`:

```java
import io.pipelogiq.sdk.core.client.StageDefinition;
import java.time.Duration;

var current = client.pipelines().get(pipelineId);
var completed = client.pipelines().waitForCompletion(
    pipelineId, Duration.ofMinutes(2), Duration.ofMillis(500));
System.out.println(completed.status()); // Terminal can mean failed or cancelled, too.

// Append only when your application intends to add this work.
var appended = client.pipelines().append(pipelineId, StageDefinition.of(RecordOrder.class));
```

Completion waits are bounded local polling. `waitForCompletionAsync` defaults to 250 ms polling, ends exceptionally on API/invalid-response errors and reports its own timeout. Cancelling its future stops polling/current HTTP work. It does not cancel a pipeline already accepted by the server.

Management decisions are explicit and independent:

```java
client.stages().approve(stageId); // For a stage actually waiting for approval.
// Alternative decision: client.stages().reject(stageId, "Budget not approved");
// Explicit cancellation: client.pipelines().cancel(pipelineId);
```

All operations also have `...Async` forms. Approval/rejection validity is checked by the server; rejection requires a reason. Generic approval does not send a notification for you. Agent confirmations have their own [delivery and approval workflow](../sdk-agent/README.md#modes-and-approvals).

When a handler adds follow-up work as part of its result, use result append instead of a separate management request:

```java
import io.pipelogiq.sdk.core.client.StageDefinition;
import io.pipelogiq.sdk.core.execution.StageResult;

// Return from an executing handler; RecordOrder must be registered on a worker.
return StageResult.success().append(StageDefinition.of(RecordOrder.class).toJson());
```

The worker submits these additions with the current result. `StageResult.append` currently accepts a wire `ObjectNode`; `StageDefinition.toJson()` is the supported typed-definition bridge. Avoid appending the same work both through the API and through a result.

## Events, application logs and API errors

A no-input handler can be submitted through the event entry point. `handler` below is a registered `StageRef<Void>` or no-input handler class:

```java
import io.pipelogiq.sdk.core.client.LogLevel;

var event = client.event("Order recorded", handler).context("orderId", "123").send();
var log = client.log(LogLevel.INFORMATION, "Order service started")
    .label("service", "orders").send();
```

An ordered pipeline can include `.event(name, handler)` between normal stages. Application logs support labels, not pipeline execution context. For logs attached to an executing stage, use `StageContext.logInfo/logWarning/logError`.

Non-success API responses raise `io.pipelogiq.sdk.core.api.ApiException`, exposing `statusCode()`, `retryAfter()` and an explicitly accessed `body()`. The exception's normal message omits the raw body. Async callers must inspect the future's failure; synchronous callers receive an exception. Handle API transport errors separately from a successfully fetched pipeline whose business status is `FAILED`. Do not log raw response bodies or application keys indiscriminately.
