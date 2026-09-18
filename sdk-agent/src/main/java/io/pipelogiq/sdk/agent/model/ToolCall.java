package io.pipelogiq.sdk.agent.model;

import java.util.*;

public record ToolCall(String tool, Map<String, Object> params, String resultKey) {
  public ToolCall {
    Objects.requireNonNull(tool, "tool");
    params = params == null ? Map.of() : Collections.unmodifiableMap(new LinkedHashMap<>(params));
  }

  public ToolCall(String tool, Map<String, Object> params) {
    this(tool, params, null);
  }

  public String effectiveResultKey() {
    return resultKey == null || resultKey.isBlank() ? tool : resultKey;
  }
}
