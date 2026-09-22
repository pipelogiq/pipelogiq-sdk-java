package io.pipelogiq.sdk.core.client;

import com.fasterxml.jackson.databind.JsonNode;
import io.pipelogiq.sdk.core.Json;
import io.pipelogiq.sdk.core.execution.StageContext;
import java.time.Instant;
import java.util.List;
import java.util.Map;

/** Created or retrieved pipeline, including typed status and decoded context. */
public final class PipelineResponse extends ApiResponse {
  public PipelineResponse(JsonNode value) {
    super(value);
    requiredId("id");
  }

  public long id() {
    return requiredId("id");
  }

  public String name() {
    return text("name");
  }

  public PipelineStatus status() {
    return PipelineStatus.fromWire(statusName());
  }

  public String statusName() {
    return text("status");
  }

  public boolean isTerminal() {
    Boolean value = bool("isTerminal");
    return value != null ? value : status().isTerminal();
  }

  public boolean wasExisting() {
    return Boolean.TRUE.equals(bool("wasExisting"));
  }

  public String idempotencyKey() {
    return text("idempotencyKey");
  }

  public String traceId() {
    return text("traceId");
  }

  public Instant createdAt() {
    return instant("createdAt");
  }

  public Instant finishedAt() {
    return instant("finishedAt");
  }

  public List<StageResponse> stages() {
    return list("stages", StageResponse::new);
  }

  public List<Label> labels() {
    return list(
        "pipelineKeywords", n -> new Label(n.path("key").asText(), n.path("value").asText()));
  }

  public Map<String, Object> context() {
    return decodedContext().snapshot();
  }

  public <T> T context(String key, Class<T> type) {
    return decodedContext().get(key, type);
  }

  private StageContext decodedContext() {
    return new StageContext(
        Json.object().set("contextItems", data.path("pipelineContextItems").deepCopy()));
  }
}
