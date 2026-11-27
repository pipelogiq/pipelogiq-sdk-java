# Testing the Java SDK and applications

Use the smallest layer that proves the behavior. A business-logic unit test does not prove leases; a provider fixture does not prove live model quality. The repository keeps deterministic tests separate from explicitly configured live infrastructure tests.

## Test ordinary stage logic

For a pure handler, directly call it with a fresh execution context. This JUnit 5 test belongs in `src/test/java/example/` beside the [getting-started](getting-started.md) project:

```java
package example;

import io.pipelogiq.sdk.core.Json;
import io.pipelogiq.sdk.core.execution.StageContext;
import java.math.BigDecimal;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ValidateOrderTest {
  @Test
  void carriesValidatedOrderToContext() {
    var context = new StageContext(Json.object());
    var order = new Order("123", new BigDecimal("42.50"));
    var result = new ValidateOrder().execute(order, context);
    assertTrue(result.toJson(context).path("isSuccess").asBoolean());
    assertEquals(order, context.require("validatedOrder", Order.class));
  }
}
```

For the standalone POM in getting started, add this dependency inside `<dependencies>` and this plugin inside `<build><plugins>` (versions match this repository's test toolchain):

```xml
<dependency>
  <groupId>org.junit.jupiter</groupId>
  <artifactId>junit-jupiter</artifactId>
  <version>5.14.4</version>
  <scope>test</scope>
</dependency>
```

```xml
<plugin>
  <groupId>org.apache.maven.plugins</groupId>
  <artifactId>maven-surefire-plugin</artifactId>
  <version>3.6.0</version>
</plugin>
```

Run `mvn test` in that consumer project. A direct call checks your logic; it bypasses registry serialization, lease handling, scope ownership and server transitions. Use `HandlerRegistry` fixtures when testing those local execution boundaries, and a live server for durable behavior. A bare `StageContext` has no `pipelogiq()` client unless one is provided explicitly.

## Test agent decisions without a provider

Add the test helper and your chosen test framework:

```xml
<dependency>
  <groupId>com.pipelogiq</groupId>
  <artifactId>pipelogiq-sdk-testing</artifactId>
  <version>0.5.1</version>
  <scope>test</scope>
</dependency>
```

The helper does not impose a test framework on consumers. The following JUnit 5 test exercises the registered production agent handlers with a scripted planner and native fixture:

```java
import io.pipelogiq.sdk.agent.tools.NativeTool;
import io.pipelogiq.sdk.agent.tools.ToolDefinition;
import io.pipelogiq.sdk.testing.AgentTestHarness;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class AgentFlowTest {
  @Test
  void readsStatusAndFinishes() {
    var harness = AgentTestHarness.create()
        .withNativeTool(new ToolDefinition("status", "Read service status").mutating(false),
            (parameters, context) -> NativeTool.Output.success(Map.of("status", "ready")))
        .withScenario(scenario -> scenario
            .thenCallTool("status")
            .thenFinishWith("Service is ready")
            .strict());
    var result = harness.run("Check the service", "test-session");
    assertTrue(result.isSuccess());
    assertFalse(result.isWaitingForApproval());
    assertEquals("Service is ready", result.finalResponse());
    assertEquals(List.of("status"), result.toolCallsExecuted());
  }
}
```

Every run starts the scenario script from its beginning. The same harness retains its configured session/memory stores across runs, matching production defaults; use a fresh harness when tests must be isolated. Reusing a session ID tests history continuity. In-memory history defaults to two-hour TTL and at most 24 prior turns supplied to the first think call. Inject stores with `withSessionStore/withMemoryStore` when testing persistence behavior.

`withApprovalDecision(true)` explicitly approves scripted confirmation. `withApprovalDecision(false, reason)` explicitly rejects it. Without a decision, a successful delivered confirmation remains waiting. The harness supplies a captured test notification channel and reply target by default, so ordinary confirmation tests need no extra notification wiring. Supply a custom router for delivery-failure or custom-channel scenarios; do not make approval implicit merely to get a green test.

The harness accepts custom planners, policies, critics, lifecycle observers and notification routers. Inspect `stageResults()`, `notifications()`, `contextSnapshot()` and `getContextValue(key, Class)` in addition to the final answer. `isSuccess()` means completion through the responder without a failed stage, not merely successful execution of the first handler.

The harness is sequential. It executes the production stage/JSON boundaries but does not emulate retry delays, leases, concurrent scheduling or durable transactions. External HTTP tools are not registered through its native-tool helper; use a loopback HTTP fixture or server integration test for HTTP/OpenAPI behavior.

## Repository verification layers

Run from the repository root, sequentially in one checkout:

```sh
./mvnw -B clean verify
python3 scripts/release_versions.py
python3 -m unittest discover -s scripts -p 'test_*.py' -v
python3 scripts/verify-packages.py
```

Use JDK 17 or 21. The first command runs the reactor and deterministic tests; infrastructure-gated tests may be skipped when their configuration is absent. The package script installs to an isolated local repository and compiles independent consumers against packaged JARs. It does not publish to a remote registry.

| Layer | What it verifies | What it does not establish |
| --- | --- | --- |
| Unit/registry tests | Configuration, JSON, classification, scope cleanup, typed APIs | Live service availability or server policy |
| Loopback HTTP/broker fixtures | Actual request/response protocol, errors, routing and cancellation | Paid provider accounts, model quality or delivery to a real Telegram chat |
| Agent harness | Production agent decisions and stage boundaries with a deterministic planner | Distributed concurrency, leases and retry delays |
| Package consumer verification | Published-shaped dependencies, compiled APIs and Java bytecode compatibility | Registry publication |
| SDK Lab | Real Pipelogiq, HTTP/AMQP workers, Redis/PostgreSQL and server scenarios | Production load or every server policy combination |
| Cross-language stores | Actual .NET → Java → .NET persisted value exchange | Arbitrary CLR object reconstruction |

## Live Lab and cross-language checks

Start/configure the adjacent SDK Lab first, following its own project instructions. These commands create real isolated test resources and archive reports locally:

```sh
python3 scripts/run-lab.py --repeat 2
python3 scripts/cross-language-stores.py --dotnet /absolute/path/to/dotnet8
```

The strict Lab runner rejects unexpected infrastructure skips. The cross-language script requires a working .NET SDK/runtime for its net8 fixture and real Redis/PostgreSQL; it verifies two specific Java interop tests and .NET assertions. It is separate from ordinary Lab execution. No NuGet or Maven Central publication is required.

Reports and packaged artifacts are ignored local output and may be replaced by later builds. The dated [September 22 verification](ergonomics-verification.md), [initial release report](release-0.5.0.md) and [earlier validation](validation.md) preserve what actually ran, including version, skips and environment limits. Do not convert a historical report into a current test claim by editing its numbers.
