package io.pipelogiq.sdk.agent.model;

import java.util.List;

public record CriticVerdict(
    boolean approved,
    String feedback,
    List<String> concerns,
    Double confidence,
    String rawVerdictJson,
    Usage tokenUsage) {
  public CriticVerdict {
    concerns = concerns == null ? List.of() : List.copyOf(concerns);
  }

  public static CriticVerdict approve() {
    return new CriticVerdict(true, null, List.of(), null, null, null);
  }

  public static CriticVerdict reject(String reason) {
    return new CriticVerdict(false, reason, List.of(), null, null, null);
  }
}
