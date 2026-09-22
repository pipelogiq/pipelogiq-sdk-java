package io.pipelogiq.sdk.core.client;

import com.fasterxml.jackson.databind.JsonNode;

/** Pipeline and run created by a manual schedule trigger. */
public final class ScheduleTriggerResponse extends ApiResponse {
  public ScheduleTriggerResponse(JsonNode value) {
    super(value);
    requiredId("pipelineId");
    requiredId("runId");
  }

  public long pipelineId() {
    return requiredId("pipelineId");
  }

  public long runId() {
    return requiredId("runId");
  }

  public String trigger() {
    return text("trigger");
  }
}
