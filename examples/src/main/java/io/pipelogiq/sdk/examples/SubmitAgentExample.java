package io.pipelogiq.sdk.examples;

import io.pipelogiq.sdk.Pipelogiq;
import io.pipelogiq.sdk.agent.AgentConstants;
import io.pipelogiq.sdk.agent.model.OrchestratorInput;
import io.pipelogiq.sdk.core.builders.StageOptions;
import io.pipelogiq.sdk.core.client.StageRef;
import java.time.Duration;

/** Submit only while AgentExample is running. The worker may make billable provider calls. */
public final class SubmitAgentExample {
  public static void main(String[] args) {
    if (args.length == 0 || args[0].equals("help")) {
      System.out.println("SubmitAgentExample <requestId> <sessionId> \"<message>\"");
      return;
    }
    if (args.length != 3) throw new IllegalArgumentException("Expected <requestId> <sessionId> <message>");
    var orchestrator = StageRef.of(AgentConstants.ORCHESTRATOR_HANDLER_NAME, OrchestratorInput.class);
    try (var client = Pipelogiq.connect("pipelogiq.yml")) {
      var created = client.pipeline("Agent request " + args[0])
          .idempotencyKey("demo-agent-" + args[0])
          .stage(orchestrator, new OrchestratorInput(args[2], args[1]), new StageOptions().maxRetries(0))
          .send();
      System.out.println("Pipeline ID: " + created.id());
      var completed = client.pipelines().waitForCompletion(created.id(), Duration.ofMinutes(3));
      System.out.println("Status: " + completed.status());
      System.out.println("Answer: " + completed.context(AgentConstants.FINAL_RESPONSE, String.class));
    }
  }
}
