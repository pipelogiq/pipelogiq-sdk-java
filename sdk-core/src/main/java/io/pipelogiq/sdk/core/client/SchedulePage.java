package io.pipelogiq.sdk.core.client;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.List;

/** Typed response containing schedules. */
public final class SchedulePage extends ApiResponse {
  public SchedulePage(JsonNode value) {
    super(value);
  }

  public List<ScheduleResponse> schedules() {
    return list("schedules", ScheduleResponse::new);
  }

  public String nextCursor() {
    return text("nextCursor");
  }

  public boolean hasNext() {
    return nextCursor() != null && !nextCursor().isBlank();
  }
}
