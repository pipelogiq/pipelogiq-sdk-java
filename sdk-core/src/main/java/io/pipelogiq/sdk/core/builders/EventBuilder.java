package io.pipelogiq.sdk.core.builders;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.pipelogiq.sdk.core.PipelogiqOptions;
import io.pipelogiq.sdk.core.api.PipelogiqApiClient;
import java.util.concurrent.CompletableFuture;

/** Standalone event with the same scheduler ordering, leases and retries as pipeline stages. */
public final class EventBuilder implements AutoCloseable {
  private final PipelineBuilder pipeline;

  private EventBuilder(String name, String handler, PipelineBuilder pipeline) {
    this.pipeline = pipeline.asEvent(name, handler);
  }

  public static EventBuilder create(String name, String handler, PipelogiqOptions options) {
    return new EventBuilder(name, handler, PipelineBuilder.create(name, options));
  }

  public static EventBuilder create(String name, String handler, PipelogiqApiClient api) {
    return new EventBuilder(name, handler, PipelineBuilder.create(name, api));
  }

  public static EventBuilder create(String name, Class<?> handler, PipelogiqOptions options) {
    return create(name, PipelineBuilder.handlerName(handler), options);
  }

  public static EventBuilder create(String name, Class<?> handler, PipelogiqApiClient api) {
    return create(name, PipelineBuilder.handlerName(handler), api);
  }

  public EventBuilder addLabel(String k, String v) {
    pipeline.addLabel(k, v);
    return this;
  }

  public EventBuilder addContextItem(String k, Object v) {
    pipeline.addContextItem(k, v);
    return this;
  }

  public EventBuilder addSensitiveContextItem(String k, Object v) {
    pipeline.addSensitiveContextItem(k, v);
    return this;
  }

  public ObjectNode build() {
    return pipeline.build();
  }

  public JsonNode send() {
    return pipeline.send();
  }

  public CompletableFuture<JsonNode> sendAsync() {
    return pipeline.sendAsync();
  }

  public void close() {
    pipeline.close();
  }
}
