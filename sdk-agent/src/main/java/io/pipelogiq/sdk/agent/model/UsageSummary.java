package io.pipelogiq.sdk.agent.model;

import java.math.BigDecimal;
import java.util.List;

/** Aggregate provider-reported usage for one pipeline run, not a persistent session billing cap. */
public record UsageSummary(
    int totalCalls,
    long inputTokens,
    long outputTokens,
    long cacheReadTokens,
    long cacheCreationTokens,
    BigDecimal estimatedCostUsd,
    List<ModelUsageSummary> models) {
  public UsageSummary {
    estimatedCostUsd = estimatedCostUsd == null ? BigDecimal.ZERO : estimatedCostUsd;
    models = models == null ? List.of() : List.copyOf(models);
  }
}
