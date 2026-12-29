# Runnable Java SDK cookbook

Start with the orders worker and producer as two separate processes. Keep that boundary in production: deploy the worker as a continuously running service, while APIs, jobs and CLIs submit work through the typed client without hosting handlers. Each later recipe introduces one feature and reuses the same configuration. The SDK owns polling, connections, leases and shutdown.

| Recipe | Entry point | What it demonstrates |
| --- | --- | --- |
| Minimal worker | `OrdersExample` | Config, two stage classes, managed lifetime |
| Minimal producer | `CreateOrder` | One typed order submission and SDK-managed completion wait |
| Submit, inspect and wait | `CreatePipelineExample` | Typed requests/responses, failure and idempotency |
| Independent producer | `IndependentProducerExample` | `StageRef<T>` without worker implementation imports |
| Retry and dynamic workflow | `WorkflowExample` | Server retries, context, stage options and appended work |
| Schedule management | `ScheduleExample` | Cron, interval, one-shot and lifecycle commands |
| Spring Boot worker | `spring.SpringOrdersApplication` | The same business stages as managed Spring beans |
| Offline agent | `AgentHarnessExample` | Deterministic planner and real agent handlers/tools |
| Provider-backed agent | `AgentExample`, `SubmitAgentExample` | Separate worker and task submission |

## Build and terminal setup

Use JDK 17 or 21. `java -version` and the Maven wrapper must use the intended JDK. The wrapper downloads Maven automatically. For server-backed recipes you also need a running Pipelogiq API and an application API key. Use the [server quickstart](https://github.com/pipelogiq/pipelogiq/blob/main/docs/quickstart.md) or an existing disposable SDK Lab installation.

Build from the **repository root**. `install` copies packages to your local Maven repository; it does not publish to Maven Central. The examples module has optional dependencies so all recipes compile together. An ordinary plain worker needs only `com.pipelogiq:pipelogiq-sdk:0.5.1`.

macOS / Linux, bash or zsh:

```sh
./mvnw -B install
cd examples
../mvnw -q dependency:build-classpath -Dmdep.outputFile=target/classpath.txt
export EXAMPLE_CP="target/classes:$(cat target/classpath.txt)"
export PIPELOGIQ_API_URL="http://localhost:8081"
export PIPELOGIQ_API_KEY="replace-with-your-application-key"
function example() {
  java -cp "$EXAMPLE_CP" "io.pipelogiq.sdk.examples.$1" "${@:2}"
}
```

Windows PowerShell:

```powershell
.\mvnw.cmd -B install
Set-Location examples
..\mvnw.cmd -q dependency:build-classpath "-Dmdep.outputFile=target/classpath.txt"
$ExampleClasspath = "target/classes;" + (Get-Content -Raw target/classpath.txt).Trim()
$env:PIPELOGIQ_API_URL = "http://localhost:8081"
$env:PIPELOGIQ_API_KEY = "replace-with-your-application-key"
function example {
  param([string]$MainClass)
  & java -cp $ExampleClasspath ("io.pipelogiq.sdk.examples." + $MainClass) @args
}
```

Keep the working directory at `examples/`: plain programs read `pipelogiq.yml` there. In each additional terminal, set up the classpath, environment and `example` function again; no rebuild is needed. All commands below work with either helper. The full equivalent of `example OrdersExample` is `java -cp "$EXAMPLE_CP" io.pipelogiq.sdk.examples.OrdersExample` on macOS/Linux, or `java -cp $ExampleClasspath io.pipelogiq.sdk.examples.OrdersExample` on PowerShell.

## 1. Start the minimal worker

Terminal A:

```sh
example OrdersExample
```

The complete setup remains:

```java
Pipelogiq.worker()
    .config("pipelogiq.yml")
    .stages(ValidateOrder.class, RecordOrder.class)
    .run();
```

The process stays running and represents a dedicated worker service. The server shows worker `orders-java` as online after bootstrap. Press Ctrl+C to stop it; the SDK stops intake and drains active work. Starting a worker does not submit pipelines.

Read [ValidateOrder.java](src/main/java/io/pipelogiq/sdk/examples/ValidateOrder.java), [RecordOrder.java](src/main/java/io/pipelogiq/sdk/examples/RecordOrder.java) and [Order.java](src/main/java/io/pipelogiq/sdk/examples/Order.java). Validation stores an `Order` in context; the second stage uses `context.require("validatedOrder", Order.class)`. The demo records `recorded=true`; it does not charge a customer or write an order to a database. `@Stage` names are stable contracts shared with producers.

HTTP is the default. To use AMQP, set `PIPELOGIQ_TRANSPORT=amqp` before starting the worker (`export PIPELOGIQ_TRANSPORT=amqp` or `$env:PIPELOGIQ_TRANSPORT="amqp"`). The same code and stages work. Broker settings come from authenticated bootstrap and must be reachable from your machine. Restore `http` to switch back. `PIPELOGIQ_WORKER_NAME` can override the example worker name.

## 2. Submit, inspect and wait

Leave the worker running. Terminal B:

```sh
example CreateOrder
```

[CreateOrder.java](src/main/java/io/pipelogiq/sdk/examples/CreateOrder.java) contains the complete minimal producer: connect, submit two stages and wait up to 60 seconds. It does not start or register a worker. In production the same producer code belongs in an API service, scheduled job or another application. It prints `Pipeline <id>: COMPLETED` and `Recorded: true`. Running it again reuses the same pipeline because its key is `demo-order-intro-123`. Change that key and order ID for a new operation. The SDK waits for any terminal status, so business code should inspect the returned status before treating the operation as successful.

For custom inputs and separate submit/inspect/wait operations, use the fuller CLI:

```sh
example CreatePipelineExample submit order-001 42.50
```

Expected output:

```text
Pipeline ID: <id>
Next: CreatePipelineExample wait <id>
```

Replace `123` below with that ID:

```sh
example CreatePipelineExample get 123
example CreatePipelineExample wait 123 60
```

`get` is a snapshot; it may show `PENDING` or `RUNNING`. `wait` uses the SDK completion wait and normally prints:

```text
Pipeline 123: COMPLETED
Recorded: true
ValidateOrder: COMPLETED
RecordOrder: COMPLETED
```

The last argument is a local timeout in seconds, default 60. A timeout stops this client's wait; it does not cancel the durable server pipeline. Inspect or wait again with the same ID. No polling loop belongs in the example.

The idempotency key is `demo-order-<orderId>`. Repeating the same submission returns the same pipeline ID. Choose a new order ID for a new business operation; do not reuse an order ID with a changed payload.

## 3. Observe validation failure and idempotency

```sh
example CreatePipelineExample validate-failure rejected-001
example CreatePipelineExample idempotency repeated-001
```

The first submits amount `-1.00`, waits and prints `FAILED`, `Recorded: false`, and `VALIDATION_ERROR` on the validation stage. This is an expected business failure, not a connection error. No record stage business operation runs.

The second sends the same valid order twice. It prints equal `First ID` and `Second ID`, `Same pipeline: true`, then waits for completion. It uses a separate `demo-idempotency-<orderId>` key. Pipeline-creation idempotency does not make arbitrary external side effects exactly once; real payment/database handlers still need business-operation deduplication.

`example CreatePipelineExample help` prints the CLI without loading configuration or connecting.

## 4. Submit without depending on worker classes

```sh
example IndependentProducerExample external-001 15.00
```

[IndependentProducerExample.java](src/main/java/io/pipelogiq/sdk/examples/IndependentProducerExample.java) declares its own DTO with the shared JSON contract and uses:

```java
StageRef<OrderCommand> validate = StageRef.of("ValidateOrder", OrderCommand.class);
StageRef<Void> record = StageRef.noInput("RecordOrder");
```

It imports no `ValidateOrder` or `RecordOrder` implementation, submits through the typed references, then waits. Expected result: `COMPLETED` and `Recorded: true`. In separate services, put agreed names and DTOs in a small contracts module, or maintain an equivalent versioned contract in each language.

## 5. Server retries, context and dynamic stages

Stop the basic worker in Terminal A and start the extended worker:

```sh
example WorkflowExample worker
```

Terminal B:

```sh
example WorkflowExample submit workflow-001
```

The workflow validates the order, simulates an inventory outage on the first attempt, succeeds on a server-scheduled retry, records the order and returns a dynamically appended audit stage. `StageOptions` defines a 15-second timeout, two retries, exponential backoff and the retryable error code. No sleep or retry loop exists in the handler.

Expected final output:

```text
Pipeline <id>: COMPLETED
Inventory available: true
Audit appended: true
Stages: 5
```

Use a fresh order ID to watch retries again. The appended stage is returned with `StageResult.append(StageDefinition.of(...).toJson())`; this is the current result API's descriptor conversion, not hand-written protocol JSON. [WorkflowExample.java](src/main/java/io/pipelogiq/sdk/examples/WorkflowExample.java) contains the entire recipe.

## 6. Create and manage schedules

Keep an orders worker running. The basic or extended worker both execute the schedule's two ordinary order stages. Schedule creation is an explicit producer action and is separate from worker startup.

```sh
example ScheduleExample cron demo-weekdays "0 9 * * 1-5" Europe/Tallinn
example ScheduleExample interval demo-interval 60
example ScheduleExample once demo-once 60
example ScheduleExample list
example ScheduleExample get demo-weekdays
```

Cron has **five fields**, not Quartz's seconds field. The optional time zone defaults to UTC. `interval` is in whole seconds with a minimum of 10. `once` schedules a single run the given number of seconds from now and is archived after firing. `apply()` upserts an application-scoped name; use separate names for these three recipes.

Each create/get command prints `Schedule <name>: ACTIVE, kind=<kind>, next=<time>`. A run with outcome `Created` has its own pipeline. Server `v0.5.2` skips automatic ticks with `NoWorker` when the application has no live worker. Recurring schedules remain active until you pause or archive them; the example worker records context only.

Manage an existing definition:

```sh
example ScheduleExample pause demo-weekdays
example ScheduleExample trigger demo-weekdays
example ScheduleExample history demo-weekdays
example ScheduleExample resume demo-weekdays
```

`trigger` prints a pipeline ID; use `CreatePipelineExample wait <id>` to wait for that run. Manual triggering does not move the regular schedule cursor. `history` prints the first page of runs, pipeline IDs/statuses and a next cursor when present; the typed API supports fetching subsequent pages. A newly triggered pipeline may still be running when history is read.

Clean up recurring examples when finished:

```sh
example ScheduleExample archive demo-weekdays
example ScheduleExample archive demo-interval
example ScheduleExample get demo-once
```

If the one-shot has not fired and you want to cancel its future tick, archive it too. Archive retains the definition/history; it does not cancel pipelines already created.

## 7. Run the same stages with Spring Boot

Stop the plain worker, then run:

```sh
example spring.SpringOrdersApplication
```

The starter discovers the two imported stage beans, binds classpath [application.yml](src/main/resources/application.yml), starts the worker and closes it with the application context. No worker lifecycle or shutdown hook is written in the application. `PIPELOGIQ_API_URL`, `PIPELOGIQ_API_KEY`, `PIPELOGIQ_WORKER_NAME` and `PIPELOGIQ_TRANSPORT` work for both plain and Spring examples.

The configuration sets `spring.main.keep-alive: true`. This example is a non-web Spring application; that setting keeps the JVM running while the worker's background threads listen. Keep it for a standalone Spring worker without a web server. To verify its lifetime, leave Terminal A running after bootstrap, submit an order from Terminal B, then press Ctrl+C in Terminal A to stop it.

Use the same producer commands from Terminal B with a fresh order ID. The stage source files are unchanged. They are stateless singleton beans in this introductory application. For invocation-scoped database/services, use the starter's `@Scope("pipelogiq-stage")` as described in [advanced runtime integration](../docs/advanced-runtime.md); declaring a singleton stage does not automatically give its dependencies per-invocation lifetimes.

## 8. Run an agent without a provider or server

```sh
example AgentHarnessExample
```

No `PIPELOGIQ_*` or `AGENT_*` credentials are needed for this command. It scripts a planner decision, executes a native tool through the real agent handlers, and prints:

```text
Success: true
Tools: [service_status]
Answer: The service is ready.
Executed stages: <count>
```

The harness verifies agent decisions, tool invocation and context serialization. It does not simulate durable server retries, queues, distributed execution or persistence. Use Lab and the provider-backed path for those boundaries.

## 9. Run a real agent worker and submit separately

This recipe calls OpenAI from the worker when it receives a task, and can incur provider charges. Use `AgentHarnessExample` for offline experiments. The demo tool is read-only and returns a local constant; the answer text is model-generated.

Terminal A, in addition to the Pipelogiq settings, configure a model available to your provider account and its key:

```sh
export AGENT_MODEL="your-available-model-id"
export AGENT_API_KEY="your-provider-api-key"
example AgentExample
```

PowerShell equivalents:

```powershell
$env:AGENT_MODEL = "your-available-model-id"
$env:AGENT_API_KEY = "your-provider-api-key"
example AgentExample
```

`AgentExample` starts only a worker. It registers the agent runtime and its native `service_status` tool. The example limits the think steps and output tokens and uses bounded provider requests; these are not a provider billing cap. Provider keys stay in worker configuration, not pipeline payloads.

Terminal B needs only the Pipelogiq API key:

```sh
example SubmitAgentExample request-001 conversation-001 "Check the demo service status"
```

It prints the pipeline ID, then the terminal status and the response from typed context. Keep a session ID to continue a conversation while the worker is alive; this minimal example uses in-memory stores. Use a new request ID for each new message. Repeating the same request ID and message reuses the existing pipeline. The three-minute local wait can time out while server work continues; inspect the pipeline by ID instead of generating a new request accidentally.

See [advanced runtime integration](../docs/advanced-runtime.md) for durable stores, confirmations and observability. None of the default build/tests makes paid provider requests.

## Troubleshooting and verification

| Symptom | Check |
| --- | --- |
| `apiKey is required` or missing variable | Set `PIPELOGIQ_API_KEY` in **each** terminal. |
| Configuration file not found | Run plain examples from `examples/`, where `pipelogiq.yml` resides. |
| `ClassNotFoundException` | Build/install first, generate the classpath, and preserve the OS-specific separator. |
| Pipeline stays pending | Start a worker with the same application key and matching stage names. |
| Re-running shows an old result | The business ID is part of the idempotency key; choose a new ID for a new run. |
| AMQP cannot connect | Check the broker address returned by server bootstrap is reachable from this machine. |
| Validation example exits normally despite `FAILED` | That command deliberately verifies an expected terminal business failure. |
| Schedule has no automatic run | Inspect its status/next time and ensure an appropriate worker is online. |

From the repository root, `./mvnw -B -pl examples -am test` runs the deterministic example checks (PowerShell: `.\mvnw.cmd -B -pl examples -am test`). These cover the real sample business stages, rejection, retry recovery, dynamic-stage descriptor and offline agent. Full transport/Boot/real-server checks belong to the integration and Lab suites described in the repository guides.
