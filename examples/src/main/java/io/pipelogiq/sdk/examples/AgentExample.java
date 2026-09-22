package io.pipelogiq.sdk.examples;

import io.pipelogiq.sdk.Pipelogiq;
import io.pipelogiq.sdk.agent.AgentRuntime;
import io.pipelogiq.sdk.agent.llm.Provider;
import io.pipelogiq.sdk.agent.tools.*;
import java.time.Duration;
import java.util.Map;

/** Production provider example. Provider/model/key are explicit application settings. */
public final class AgentExample {
  public static void main(String[] args) {
    if (args.length == 1 && args[0].equals("help")) {
      System.out.println("AgentExample starts a worker; set AGENT_MODEL and AGENT_API_KEY for OpenAI.");
      System.out.println("Submit separately with SubmitAgentExample, or use AgentHarnessExample offline.");
      return;
    }
    if (args.length != 0) throw new IllegalArgumentException("AgentExample accepts no arguments (or help)");
    var runtime =
        AgentRuntime.builder()
            .react()
            .provider(Provider.OPENAI, required("AGENT_MODEL"), required("AGENT_API_KEY"))
            .configure(options -> {
              options.maxThinkSteps = 4;
              options.maxOutputTokens = 512;
              options.requestTimeout = Duration.ofSeconds(45);
              options.systemPrompt = "Use service_status to answer questions about the demo service. Be concise.";
            })
            .tool(
                new ToolDefinition("service_status", "Read local service status").mutating(false),
                (parameters, context) -> NativeTool.Output.success(Map.of("status", "ready")))
            .build();

    Pipelogiq.worker()
        .config("pipelogiq.yml")
        .configure(worker -> runtime.registerHandlers(worker.registry()))
        .run();
  }

  private static String required(String name) {
    String value = System.getenv(name);
    if (value == null || value.isBlank()) throw new IllegalArgumentException("Set " + name);
    return value;
  }
}
