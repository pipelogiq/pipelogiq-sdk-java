package io.pipelogiq.sdk.core.client;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.Duration;
import java.time.Instant;

/** Stored schedule returned by create/update or management operations. */
public final class ScheduleResponse extends ApiResponse {
  public ScheduleResponse(JsonNode value) {
    super(value);
    requiredId("id");
  }

  public long id() {
    return requiredId("id");
  }

  public String name() {
    return text("name");
  }

  public ScheduleStatus status() {
    return ScheduleStatus.fromWire(statusName());
  }

  public String statusName() {
    return text("status");
  }

  public ScheduleKind kind() {
    return ScheduleKind.fromWire(text("kind"));
  }

  public String cronExpression() {
    return text("cronExpression");
  }

  public String timeZone() {
    return text("timeZone");
  }

  public Duration interval() {
    Long value = number("intervalSeconds");
    return value == null ? null : Duration.ofSeconds(value);
  }

  public Instant runAt() {
    return instant("runAt");
  }

  public Integer definitionVersion() {
    return integer("definitionVersion");
  }

  public PipelineDefinition definition() {
    return data.hasNonNull("definition") ? new PipelineDefinition(data.get("definition")) : null;
  }

  public ScheduleHealth health() {
    return data.hasNonNull("health") ? new ScheduleHealth(data.get("health")) : null;
  }

  public OverlapPolicy overlapPolicy() {
    return OverlapPolicy.fromWire(text("overlapPolicy"));
  }

  public CatchupPolicy catchupPolicy() {
    return CatchupPolicy.fromWire(text("catchupPolicy"));
  }

  public Integer catchupMax() {
    return integer("catchupMax");
  }

  public Duration jitter() {
    Long value = number("jitterSeconds");
    return value == null ? null : Duration.ofSeconds(value);
  }

  public Instant nextRunAt() {
    return instant("nextRunAt");
  }

  public Instant lastRunAt() {
    return instant("lastRunAt");
  }

  public String lastRunStatus() {
    return text("lastRunStatus");
  }

  public Instant createdAt() {
    return instant("createdAt");
  }

  public Instant updatedAt() {
    return instant("updatedAt");
  }
}
