package io.pipelogiq.sdk.core.client;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.Instant;
import java.util.List;

/** Application log accepted by the server. */
public final class LogResponse extends ApiResponse {
  public LogResponse(JsonNode value) {
    super(value);
  }

  public String message() {
    return text("message");
  }

  public LogLevel level() {
    return LogLevel.fromWire(text("logLevel"));
  }

  public Instant createdAt() {
    return instant("created");
  }

  public List<Label> labels() {
    return list("keywords", n -> new Label(n.path("key").asText(), n.path("value").asText()));
  }
}
