package io.pipelogiq.sdk.agent;

import java.math.BigDecimal;
import java.time.Instant;

/** Typed payloads for built-in agent events. */
public final class AgentLifecycleEvents {
  private AgentLifecycleEvents() {}

  public record ToolExecuted(
      String toolName,
      boolean isSuccess,
      boolean isMutating,
      int httpStatusCode,
      String sessionId,
      String responseSummary,
      Instant occurredAt) {}

  public record ApprovalRequested(
      long stageId, long pipelineId, String sessionId, String description, Instant occurredAt) {}

  public record SessionCompleted(
      String sessionId,
      int toolCallCount,
      BigDecimal estimatedCostUsd,
      String originalMessage,
      String finalResponse,
      Instant occurredAt) {}

  public record BudgetExceeded(
      String sessionId,
      long inputTokensUsed,
      Integer inputTokensLimit,
      BigDecimal spentUsd,
      BigDecimal limitUsd,
      Instant occurredAt) {}

  public record CriticReviewed(boolean approved, String feedback, String sessionId) {}
}
