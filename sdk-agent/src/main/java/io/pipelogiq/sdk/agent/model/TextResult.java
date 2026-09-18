package io.pipelogiq.sdk.agent.model;

public record TextResult(String text, Usage tokenUsage) {
  public TextResult(String text) {
    this(text, null);
  }
}
