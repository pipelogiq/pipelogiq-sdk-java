package io.pipelogiq.sdk.examples;

import io.pipelogiq.sdk.agent.tools.NativeTool;
import io.pipelogiq.sdk.agent.tools.ToolDefinition;
import io.pipelogiq.sdk.testing.AgentTestHarness;
import io.pipelogiq.sdk.testing.AgentTestResult;
import java.util.Map;

/** Deterministic real-handler exercise: no server, broker, API keys or model-provider calls. */
public final class AgentHarnessExample {
  public static void main(String[] args) {
    var result = runScenario();
    System.out.println("Success: " + result.isSuccess());
    System.out.println("Tools: " + result.toolCallsExecuted());
    System.out.println("Answer: " + result.finalResponse());
    System.out.println("Executed stages: " + result.stageResults().size());
    if (!result.isSuccess()) throw new IllegalStateException(result.errorMessage());
  }

  public static AgentTestResult runScenario() {
    return AgentTestHarness.create()
        .withNativeTool(new ToolDefinition("service_status", "Read demo service status").mutating(false),
            (parameters, context) -> NativeTool.Output.success(Map.of("status", "ready")))
        .withScenario(script -> script.strict().thenCallTool("service_status")
            .thenFinishWith("The service is ready."))
        .run("Check service status", "deterministic-example");
  }
}
