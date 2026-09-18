package io.pipelogiq.sdk.testing;

import io.pipelogiq.sdk.agent.model.Notification;
import io.pipelogiq.sdk.core.Json;
import java.util.*;

public record AgentTestResult(
    boolean isSuccess,
    boolean isWaitingForApproval,
    String errorCode,
    String errorMessage,
    String finalResponse,
    List<String> toolCallsExecuted,
    List<AgentTestStageResult> stageResults,
    Map<String, Object> contextSnapshot,
    List<Notification> notifications) {
  public AgentTestResult {
    toolCallsExecuted = List.copyOf(toolCallsExecuted);
    stageResults = List.copyOf(stageResults);
    var values = new TreeMap<String, Object>(String.CASE_INSENSITIVE_ORDER);
    values.putAll(contextSnapshot);
    contextSnapshot = Collections.unmodifiableMap(values);
    notifications = List.copyOf(notifications);
  }

  public <T> T getContextValue(String key, Class<T> type) {
    Object value = contextSnapshot.get(key);
    return value == null ? null : Json.MAPPER.convertValue(value, type);
  }
}
