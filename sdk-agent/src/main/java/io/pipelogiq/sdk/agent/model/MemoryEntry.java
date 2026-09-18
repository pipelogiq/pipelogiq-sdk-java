package io.pipelogiq.sdk.agent.model;

import java.time.Instant;
import java.util.UUID;

public record MemoryEntry(
    String id,
    String sessionId,
    String category,
    String content,
    Instant storedAt,
    float relevanceScore) {
  public MemoryEntry(String sessionId, String category, String content) {
    this(
        UUID.randomUUID().toString().replace("-", ""),
        sessionId,
        category,
        content,
        Instant.now(),
        0);
  }

  public MemoryEntry withScore(float score) {
    return new MemoryEntry(id, sessionId, category, content, storedAt, score);
  }
}
