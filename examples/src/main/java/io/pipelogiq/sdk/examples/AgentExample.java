package io.pipelogiq.sdk.examples;

import io.pipelogiq.sdk.agent.*;
import io.pipelogiq.sdk.agent.llm.Provider;
import io.pipelogiq.sdk.agent.model.OrchestratorInput;
import io.pipelogiq.sdk.agent.tools.*;
import io.pipelogiq.sdk.core.PipelogiqOptions;
import io.pipelogiq.sdk.http.HttpPipelineRunner;
import java.time.Duration;
import java.util.Map;

/**
 * Production provider example; requires an explicitly configured key and may incur provider
 * charges.
 */
public final class AgentExample {
  public static void main(String[] args) throws Exception {
    var options =
        PipelogiqOptions.builder()
            .apiUrl(System.getenv("PIPELOGIQ_API_URL"))
            .apiKey(System.getenv("PIPELOGIQ_API_KEY"))
            .workerName("agent-java")
            .build();
    var agent = new AgentOptions().react();
    agent.provider = Provider.OPENAI;
    agent.model = System.getenv("AGENT_MODEL");
    agent.apiKey = System.getenv("AGENT_API_KEY");
    if (agent.model == null || agent.apiKey == null)
      throw new IllegalArgumentException("Set AGENT_MODEL and AGENT_API_KEY");
    var tools =
        new ToolRegistry()
            .register(
                new ToolDefinition("service_status", "Read local service status").mutating(false),
                (parameters, context) ->
                    NativeTool.Output.success(Map.of("service", "orders", "status", "ready")));
    var runtime = new AgentRuntime(agent, tools);
    try (var worker = new HttpPipelineRunner(options)) {
      runtime.registerHandlers(worker.registry());
      var lifetime = worker.start();
      worker.awaitReady(Duration.ofSeconds(30));
      try (var pipeline =
          AgentPipeline.create(
              new OrchestratorInput("Check the orders service", "example-session"), options)) {
        System.out.println("Agent pipeline ID: " + pipeline.send().path("id").asLong());
      }
      Runtime.getRuntime().addShutdownHook(new Thread(worker::close));
      lifetime.join();
    }
  }
}
