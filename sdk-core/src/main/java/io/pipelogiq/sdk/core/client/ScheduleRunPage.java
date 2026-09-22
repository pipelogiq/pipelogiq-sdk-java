package io.pipelogiq.sdk.core.client;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.List;

/** Typed response containing runs. */
public final class ScheduleRunPage extends ApiResponse {
  public ScheduleRunPage(JsonNode value) {
    super(value);
  }

  public List<ScheduleRunResponse> runs() {
    return list("runs", ScheduleRunResponse::new);
  }

  public String nextCursor() {
    return text("nextCursor");
  }

  public boolean hasNext() {
    return nextCursor() != null && !nextCursor().isBlank();
  }
}
