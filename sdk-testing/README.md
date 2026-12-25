# Deterministic agent testing (`com.pipelogiq:pipelogiq-sdk-testing`)

Artifact: **`com.pipelogiq:pipelogiq-sdk-testing:0.5.1`** on [Maven Central](https://central.sonatype.com/artifact/com.pipelogiq/pipelogiq-sdk-testing); normally use Maven `test` scope. Depends on `pipelogiq-sdk-agent` and runs offline — no model account, Pipelogiq server, or specific test framework required. Licensed under the [MIT License](../LICENSE).

```xml
<dependency>
  <groupId>com.pipelogiq</groupId>
  <artifactId>pipelogiq-sdk-testing</artifactId>
  <version>0.5.1</version>
  <scope>test</scope>
</dependency>
```

Minimal offline example (complete runnable file: [`AgentHarnessExample`](../examples/src/main/java/io/pipelogiq/sdk/examples/AgentHarnessExample.java)):

```java
var result = AgentTestHarness.create()
    .withNativeTool(new ToolDefinition("service_status", "Read service status").mutating(false),
        (params, ctx) -> NativeTool.Output.success(Map.of("status", "ready")))
    .withScenario(s -> s.strict().thenCallTool("service_status").thenFinishWith("The service is ready."))
    .run("Check service status", "test-session");
// Expect: result.isSuccess() == true and "The service is ready.".equals(result.finalResponse())
```

[The testing guide](../docs/testing.md#test-agent-decisions-without-a-provider) contains a complete JUnit example. [AgentHarnessExample](../examples/src/main/java/io/pipelogiq/sdk/examples/AgentHarnessExample.java) is a runnable offline example.

| Type/method | Use |
| --- | --- |
| `AgentTestHarness.create(...)` | Production agent handlers with a sequential deterministic scheduler |
| `withNativeTool` | Schema plus native fixture; validation/policy still run |
| `withScenario` | Script calls, confirmation and final responses |
| `withPlanner`, `withCritic`, `withToolPolicy` | Inject decision/policy behavior |
| `withLifecycleObserver`, `withNotificationRouter` | Assert emitted events and delivery outcomes |
| `withSessionStore`, `withMemoryStore` | Control persistence/isolation |
| `withApprovalDecision` | Explicit approve/reject decision; no automatic approval |
| `run(message, sessionId, context)` | Run a scenario through real handler and JSON boundaries |
| `AgentTestResult` | Final success/wait/error, stage outcomes, notifications and typed context |
| `MockLlmPlanner` | Scripted plan/think/synthesis, recorded invocations and strict assertions |

Each run forks the script from its beginning. Stores persist across runs of the same harness. Production/harness defaults both include in-memory session/memory stores and the 24-entry prior-history cap. Use fresh harnesses to isolate tests, or repeated session IDs to test continuity.

Success requires completing the responder without a failed stage. A delivered confirmation with no scripted decision remains waiting. The harness does not emulate server retries, concurrency, leases or durable transactions, and its native-tool helper does not install external HTTP tools. Use loopback tests and the [live Lab](../docs/testing.md#live-lab-and-cross-language-checks) for those boundaries.
