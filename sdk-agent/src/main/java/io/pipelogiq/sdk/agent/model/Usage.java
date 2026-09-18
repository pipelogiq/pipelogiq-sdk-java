package io.pipelogiq.sdk.agent.model;

import java.math.BigDecimal;

public record Usage(
    String provider,
    String model,
    int inputTokens,
    int outputTokens,
    int cacheCreationTokens,
    int cacheReadTokens,
    BigDecimal estimatedCostUsd) {
  public Usage {
    if (inputTokens < 0 || outputTokens < 0 || cacheCreationTokens < 0 || cacheReadTokens < 0)
      throw new IllegalArgumentException("Token counts must not be negative");
    estimatedCostUsd = estimatedCostUsd == null ? BigDecimal.ZERO : estimatedCostUsd;
  }
}
