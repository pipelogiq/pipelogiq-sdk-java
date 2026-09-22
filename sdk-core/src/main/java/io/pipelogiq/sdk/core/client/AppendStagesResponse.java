package io.pipelogiq.sdk.core.client;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.List;

/** Typed response containing stages. */
public final class AppendStagesResponse extends ApiResponse {
  public AppendStagesResponse(JsonNode value) {
    super(value);
  }

  public List<StageResponse> stages() {
    return list("stages", StageResponse::new);
  }
}
