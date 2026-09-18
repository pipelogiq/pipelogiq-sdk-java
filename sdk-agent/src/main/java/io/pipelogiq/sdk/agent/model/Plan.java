package io.pipelogiq.sdk.agent.model;

import java.util.List;

public record Plan(List<ToolCall> toolCalls, String directAnswer, Usage tokenUsage) {
  public Plan {
    toolCalls = toolCalls == null ? List.of() : List.copyOf(toolCalls);
  }

  public Plan(List<ToolCall> calls) {
    this(calls, null, null);
  }

  public static Plan answer(String text) {
    return new Plan(List.of(), text, null);
  }
}
