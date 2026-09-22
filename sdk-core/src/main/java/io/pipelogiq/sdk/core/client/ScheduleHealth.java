package io.pipelogiq.sdk.core.client;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.List;

/** Server-calculated recent schedule run health. */
public final class ScheduleHealth extends ApiResponse {
  public ScheduleHealth(JsonNode value) {
    super(value);
  }

  public Integer recentRuns() {
    return integer("recentRuns");
  }

  public Integer recentFailed() {
    return integer("recentFailed");
  }

  public Integer recentSkipped() {
    return integer("recentSkipped");
  }

  public List<String> outcomes() {
    return list("outcomes", JsonNode::asText);
  }

  public Double lagSeconds() {
    return data.hasNonNull("lagSeconds") ? data.get("lagSeconds").doubleValue() : null;
  }
}
