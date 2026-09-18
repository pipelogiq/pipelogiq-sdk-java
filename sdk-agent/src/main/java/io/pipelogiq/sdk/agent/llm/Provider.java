package io.pipelogiq.sdk.agent.llm;

@com.fasterxml.jackson.annotation.JsonFormat(
    shape = com.fasterxml.jackson.annotation.JsonFormat.Shape.NUMBER)
public enum Provider {
  ANTHROPIC,
  OLLAMA,
  OPENAI
}
