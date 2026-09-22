package io.pipelogiq.sdk.core.client;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.Instant;

/** One scheduled or manual execution recorded by the server. */
public final class ScheduleRunResponse extends ApiResponse {
  public ScheduleRunResponse(JsonNode value) {
    super(value);
    requiredId("id");
  }

  public long id() {
    return requiredId("id");
  }

  public Long scheduleId() {
    return number("scheduleId");
  }

  public Instant scheduledFor() {
    return instant("scheduledFor");
  }

  public Instant firedAt() {
    return instant("firedAt");
  }

  public String trigger() {
    return text("trigger");
  }

  public String outcome() {
    return text("outcome");
  }

  public String skipReason() {
    return text("skipReason");
  }

  public Long pipelineId() {
    return number("pipelineId");
  }

  public Integer definitionVersion() {
    return integer("definitionVersion");
  }

  public PipelineDefinition definition() {
    return data.hasNonNull("definition") ? new PipelineDefinition(data.get("definition")) : null;
  }

  public String error() {
    return text("error");
  }

  public PipelineStatus pipelineStatus() {
    return PipelineStatus.fromWire(text("pipelineStatus"));
  }

  public Instant pipelineFinishedAt() {
    return instant("pipelineFinishedAt");
  }
}
