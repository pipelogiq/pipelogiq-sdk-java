package io.pipelogiq.sdk.core.client;

import com.fasterxml.jackson.databind.JsonNode;
import io.pipelogiq.sdk.core.Json;
import io.pipelogiq.sdk.core.execution.StageContext;
import java.util.List;
import java.util.Map;

/** Stored business definition, without request credentials or idempotency keys. */
public final class PipelineDefinition extends ApiResponse {
  public PipelineDefinition(JsonNode value) {
    super(value);
  }

  public String name() {
    return text("name");
  }

  public List<StageDefinition> stages() {
    return list("stages", StageDefinition::fromJson);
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
