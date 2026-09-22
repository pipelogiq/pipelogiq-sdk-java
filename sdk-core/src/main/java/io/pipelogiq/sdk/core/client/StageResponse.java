package io.pipelogiq.sdk.core.client;

import com.fasterxml.jackson.databind.JsonNode;
import io.pipelogiq.sdk.core.Json;
import java.time.Instant;

/** A stage returned by pipeline status or append operations. */
public final class StageResponse extends ApiResponse {
  public StageResponse(JsonNode value) {
    super(value);
    requiredId("id");
  }

  public long id() {
    return requiredId("id");
  }

  public Long pipelineId() {
    return number("pipelineId");
  }

  public String name() {
    return text("name");
  }

  public String handlerName() {
    return text("stageHandlerName");
  }

  public StageStatus status() {
    return StageStatus.fromWire(statusName());
  }

  public String statusName() {
    return text("status");
  }

  public boolean isTerminal() {
    Boolean value = bool("isTerminal");
    return value != null ? value : status().isTerminal();
  }

  public String output() {
    return text("output");
  }

  public String inputJson() {
    return text("input");
  }

  public <T> T input(Class<T> type) {
    return inputJson() == null ? null : Json.read(inputJson(), type);
  }

  public Integer attempt() {
    return integer("attempt");
  }

  public Integer retryAttempt() {
    return integer("retryAttempt");
  }

  public String lastErrorCode() {
    return text("lastErrorCode");
  }

  public String failureDisposition() {
    return text("failureDisposition");
  }

  public String executionId() {
    return text("executionId");
  }

  public Instant nextRetryAt() {
    return instant("nextRetryAt");
  }

  public Instant createdAt() {
    return instant("createdAt");
  }

  public Instant startedAt() {
    return instant("startedAt");
  }

  public Instant finishedAt() {
    return instant("finishedAt");
  }
}
