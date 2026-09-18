package io.pipelogiq.sdk.agent.model;

import java.util.List;

public record OrchestratorInput(
    String message,
    String sessionId,
    String userId,
    ReplyTarget replyTo,
    List<Attachment> attachments,
    RunOverrides runOverrides) {
  public OrchestratorInput {
    if (message == null || message.isBlank())
      throw new IllegalArgumentException("Agent message is required");
    attachments = attachments == null ? List.of() : List.copyOf(attachments);
  }

  public OrchestratorInput(String message, String sessionId) {
    this(message, sessionId, null, null, List.of(), null);
  }
}
