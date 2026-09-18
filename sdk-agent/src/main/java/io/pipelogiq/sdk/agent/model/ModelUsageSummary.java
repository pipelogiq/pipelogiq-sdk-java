package io.pipelogiq.sdk.agent.model;

import java.math.BigDecimal;

public record ModelUsageSummary(
    String provider,
    String model,
    int calls,
    long inputTokens,
    long outputTokens,
    long cacheReadTokens,
    long cacheCreationTokens,
    BigDecimal estimatedCostUsd) {}
