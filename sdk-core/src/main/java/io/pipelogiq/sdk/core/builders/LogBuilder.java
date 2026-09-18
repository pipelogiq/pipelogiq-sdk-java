package io.pipelogiq.sdk.core.builders;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.*;
import io.pipelogiq.sdk.core.*;
import io.pipelogiq.sdk.core.api.PipelogiqApiClient;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.CompletableFuture;

/** Application log. Labels classify logs; pipeline context is intentionally not accepted. */
public final class LogBuilder implements AutoCloseable {
  private final PipelogiqApiClient api;
  private final boolean ownsApi;
  private final String level, message;
  private final ArrayNode labels = Json.MAPPER.createArrayNode();

  private LogBuilder(String level, String message, PipelogiqApiClient api, boolean ownsApi) {
    if (!List.of("Trace", "Debug", "Information", "Warning", "Error", "Critical", "None")
        .contains(level)) throw new IllegalArgumentException("Unknown log level");
    this.level = level;
    this.message = Objects.requireNonNull(message);
    this.api = api;
    this.ownsApi = ownsApi;
  }

  public static LogBuilder create(String level, String message, PipelogiqOptions options) {
    return new LogBuilder(level, message, new PipelogiqApiClient(options), true);
  }

  public static LogBuilder create(String level, String message, PipelogiqApiClient api) {
    return new LogBuilder(level, message, api, false);
  }

  public LogBuilder addLabel(String k, String v) {
    labels.add(
        Json.object()
            .put("key", PipelogiqOptions.required(k, "key"))
            .put("value", Objects.requireNonNull(v)));
    return this;
  }

  public ObjectNode build() {
    ObjectNode log =
        Json.object()
            .put("apiKey", api.options().apiKey())
            .put("message", message)
            .put("logLevel", level)
            .put("created", Instant.now().toString());
    log.set("keywords", labels.deepCopy());
    return log;
  }

  public JsonNode send() {
    return api.postLog(build());
  }

  public CompletableFuture<JsonNode> sendAsync() {
    return api.requestAsync("POST", "logs", build());
  }

  public void close() {
    if (ownsApi) api.close();
  }
}
