package io.pipelogiq.sdk.core.builders;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.*;
import io.pipelogiq.sdk.core.*;
import io.pipelogiq.sdk.core.api.PipelogiqApiClient;
import io.pipelogiq.sdk.core.client.StageDefinition;
import io.pipelogiq.sdk.core.execution.Stage;
import io.pipelogiq.sdk.core.execution.StageContext;
import java.util.*;
import java.util.concurrent.CompletableFuture;

/** Reusable mutable builder; build returns a deep snapshot. Use one builder per producer thread. */
public class PipelineBuilder implements AutoCloseable {
  protected final PipelogiqApiClient api;
  private final boolean ownsApi;
  private final String name;
  private final ArrayNode stages = Json.MAPPER.createArrayNode(),
      labels = Json.MAPPER.createArrayNode(),
      context = Json.MAPPER.createArrayNode();
  private String idempotencyKey;

  protected PipelineBuilder(String name, PipelogiqApiClient api, boolean ownsApi) {
    this.name = PipelogiqOptions.required(name, "name");
    this.api = Objects.requireNonNull(api);
    this.ownsApi = ownsApi;
  }

  public static PipelineBuilder create(String name, PipelogiqOptions options) {
    return new PipelineBuilder(name, new PipelogiqApiClient(options), true);
  }

  public static PipelineBuilder create(String name, PipelogiqApiClient api) {
    return new PipelineBuilder(name, api, false);
  }

  public PipelineBuilder withIdempotencyKey(String key) {
    idempotencyKey = PipelogiqOptions.required(key, "idempotencyKey").trim();
    return this;
  }

  public PipelineBuilder withAction(String name, String handler) {
    return withAction(name, handler, null, null);
  }

  public PipelineBuilder withAction(String name, String handler, Object input) {
    return withAction(name, handler, input, null);
  }

  public PipelineBuilder withAction(String name, String handler, StageOptions options) {
    return withAction(name, handler, null, options);
  }

  public PipelineBuilder withAction(
      String name, String handler, Object input, StageOptions options) {
    stages.add(stage(name, handler, input, options, false));
    return this;
  }

  public PipelineBuilder withAction(
      String name, Class<?> handler, Object input, StageOptions options) {
    return withAction(name, handlerName(handler), input, options);
  }

  public PipelineBuilder withAction(String name, Class<?> handler, Object input) {
    return withAction(name, handler, input, null);
  }

  public PipelineBuilder withAction(String name, Class<?> handler) {
    return withAction(name, handler, null, null);
  }

  public PipelineBuilder withAction(String name, Class<?> handler, StageOptions options) {
    return withAction(name, handler, null, options);
  }

  public PipelineBuilder withAction(Class<?> handler, Object input) {
    return withAction(handlerName(handler), handlerName(handler), input);
  }

  public PipelineBuilder withAction(Class<?> handler) {
    return withAction(handlerName(handler), handlerName(handler));
  }

  public PipelineBuilder withAction(Class<?> handler, StageOptions options) {
    return withAction(handlerName(handler), handlerName(handler), options);
  }

  public PipelineBuilder addStage(StageDefinition stage) {
    stages.add(Objects.requireNonNull(stage).toJson());
    return this;
  }

  public PipelineBuilder asEvent(String name, String handler) {
    stages.add(stage(name, handler, null, null, true));
    return this;
  }

  public PipelineBuilder asEvent(String name, Class<?> handler) {
    return asEvent(name, handlerName(handler));
  }

  /** Resolves stable annotation names while retaining support for existing class-name markers. */
  public static String handlerName(Class<?> handler) {
    Stage annotation = Objects.requireNonNull(handler).getDeclaredAnnotation(Stage.class);
    return PipelogiqOptions.required(
        annotation == null ? handler.getSimpleName() : annotation.value(), "handlerName");
  }

  public PipelineBuilder addLabel(String key, String value) {
    labels.add(
        Json.object()
            .put("key", PipelogiqOptions.required(key, "key"))
            .put("value", Objects.requireNonNull(value)));
    return this;
  }

  public PipelineBuilder addContextItem(String key, Object value) {
    context.add(StageContext.encode(key, Objects.requireNonNull(value), false));
    return this;
  }

  public PipelineBuilder addSensitiveContextItem(String key, Object value) {
    context.add(StageContext.encode(key, Objects.requireNonNull(value), true));
    return this;
  }

  public ObjectNode build() {
    ObjectNode result = definition();
    result.put("apiKey", api.options().apiKey());
    if (idempotencyKey != null) result.put("idempotencyKey", idempotencyKey);
    ArrayNode c = (ArrayNode) result.get("pipelineContextItems");
    boolean hasParent = false, hasState = false;
    for (JsonNode item : c) {
      hasParent |= item.path("key").asText().equalsIgnoreCase("traceparent");
      hasState |= item.path("key").asText().equalsIgnoreCase("tracestate");
    }
    TraceContext trace = TraceContext.current();
    if (trace == null && !hasParent) trace = TraceContext.create();
    if (trace != null) {
      if (!hasParent) c.add(StageContext.encode("traceparent", trace.traceparent(), false));
      if (!hasState && trace.tracestate() != null)
        c.add(StageContext.encode("tracestate", trace.tracestate(), false));
    }
    return result;
  }

  /** Stored definitions omit credentials, request idempotency and tracing context. */
  public ObjectNode definition() {
    ObjectNode result = Json.object().put("name", name);
    result.set("stages", stages.deepCopy());
    result.set("pipelineKeywords", labels.deepCopy());
    ArrayNode c = context.deepCopy();
    result.set("pipelineContextItems", c);
    return result;
  }

  public JsonNode send() {
    return api.createPipeline(build());
  }

  public CompletableFuture<JsonNode> sendAsync() {
    return api.createPipelineAsync(build());
  }

  public static ObjectNode stage(
      String name, String handler, Object input, StageOptions options, boolean event) {
    ObjectNode node =
        Json.object()
            .put("stageName", PipelogiqOptions.required(name, "stageName"))
            .put("stageHandlerName", PipelogiqOptions.required(handler, "handlerName"))
            .put("isEvent", event);
    if (input != null) node.put("input", Json.write(input));
    if (options != null) node.set("options", options.build());
    return node;
  }

  @Override
  public void close() {
    if (ownsApi) api.close();
  }
}
