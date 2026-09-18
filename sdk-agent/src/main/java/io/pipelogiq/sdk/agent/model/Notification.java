package io.pipelogiq.sdk.agent.model;

import java.util.Map;

public record Notification(
    String type,
    String message,
    Long confirmationStageId,
    Long pipelineId,
    Map<String, Object> metadata) {
  public Notification {
    metadata = metadata == null ? Map.of() : Map.copyOf(metadata);
  }
}
