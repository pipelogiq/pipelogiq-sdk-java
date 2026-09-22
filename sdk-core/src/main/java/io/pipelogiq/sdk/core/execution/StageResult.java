package io.pipelogiq.sdk.core.execution;

import com.fasterxml.jackson.databind.node.ObjectNode;
import io.pipelogiq.sdk.core.Json;
import java.util.*;

/** Structured outcome. Null retryability leaves classification to the server policy. */
public final class StageResult {
  private final ObjectNode result;
  private final List<ObjectNode> appended = new ArrayList<>();
  private final Map<String, Object> context = new LinkedHashMap<>();
  private final Set<String> sensitive = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);

  private StageResult(boolean success, String message) {
    result =
        Json.object()
            .put("isSuccess", success)
            .put("result", Objects.requireNonNull(message))
            .putNull("retryable")
            .put("isWaitingForApproval", false)
            .put("runNextIfCurrentFailed", false);
  }

  /** Successful execution without a result message. Context updates are still preserved. */
  public static StageResult success() {
    return success("");
  }

  public static StageResult success(String message) {
    return new StageResult(true, message);
  }

  public static StageResult failure(String message) {
    return new StageResult(false, message);
  }

  public static StageResult retryableError(String message, String code) {
    return failure(message).errorCode(code).retryable(true);
  }

  public static StageResult terminalError(String message, String code) {
    return failure(message).errorCode(code).retryable(false);
  }

  public static StageResult validationError(String message) {
    return terminalError(message, "VALIDATION_ERROR");
  }

  public static StageResult upstreamError(String message) {
    return retryableError(message, "UPSTREAM_ERROR");
  }

  public static StageResult timeout(String message) {
    return retryableError(message, "TIMEOUT");
  }

  public static StageResult rateLimitExceeded(String message) {
    return retryableError(message, "RATE_LIMIT_EXCEEDED");
  }

  public static StageResult transportUnavailable(String message) {
    return retryableError(message, "TRANSPORT_UNAVAILABLE");
  }

  public static StageResult businessRejected(String message) {
    return terminalError(message, "BUSINESS_REJECTED");
  }

  public static StageResult invalidState(String message) {
    return terminalError(message, "INVALID_STATE");
  }

  public static StageResult missingRequiredData(String message) {
    return terminalError(message, "MISSING_REQUIRED_DATA");
  }

  public static StageResult waitingForApproval(String message) {
    StageResult value = success(message);
    value.result.put("isWaitingForApproval", true);
    return value;
  }

  public String result() {
    return result.path("result").asText();
  }

  public StageResult result(String message) {
    result.put("result", Objects.requireNonNull(message));
    return this;
  }

  public StageResult retryable(Boolean value) {
    result.set("retryable", Json.value(value));
    return this;
  }

  public StageResult errorCode(String value) {
    result.put("errorCode", value);
    return this;
  }

  public StageResult nextStageId(long value) {
    result.put("nextStageId", value);
    return this;
  }

  public StageResult runNextIfCurrentFailed(boolean value) {
    result.put("runNextIfCurrentFailed", value);
    return this;
  }

  public StageResult append(ObjectNode stage) {
    appended.add(Objects.requireNonNull(stage).deepCopy());
    return this;
  }

  public StageResult context(String key, Object value) {
    StageContext.encode(key, value, false);
    context.put(key, value);
    return this;
  }

  public StageResult sensitiveContext(String key, Object value) {
    context(key, value);
    sensitive.add(key);
    return this;
  }

  public ObjectNode toJson(StageContext stage) {
    context.forEach(
        (key, value) -> {
          if (sensitive.contains(key)) stage.putSensitive(key, value);
          else stage.put(key, value);
        });
    ObjectNode output = result.deepCopy();
    ObjectNode metadata = stage.metadata();
    for (String key :
        List.of(
            "pipelineId",
            "stageId",
            "executionId",
            "attempt",
            "idempotencyKey",
            "timeoutSeconds",
            "traceparent",
            "tracestate",
            "traceId",
            "spanId")) if (metadata.has(key)) output.set(key, metadata.get(key));
    output.set("contextItems", Json.value(stage.delta()));
    output.set("logs", Json.value(stage.logs()));
    if (!appended.isEmpty()) output.set("appendedStages", Json.value(appended));
    return output;
  }
}
