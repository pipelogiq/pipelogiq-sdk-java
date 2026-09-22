package io.pipelogiq.sdk.core.builders;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.pipelogiq.sdk.core.*;
import io.pipelogiq.sdk.core.api.PipelogiqApiClient;
import io.pipelogiq.sdk.core.client.CatchupPolicy;
import io.pipelogiq.sdk.core.client.OverlapPolicy;
import io.pipelogiq.sdk.core.client.StageDefinition;
import java.time.*;
import java.util.*;
import java.util.concurrent.CompletableFuture;

/** Idempotent schedule definition, identified by its case-insensitive application-scoped name. */
public final class ScheduleBuilder implements AutoCloseable {
  private final String name;
  private final PipelogiqApiClient api;
  private final boolean ownsApi;
  private final PipelineBuilder definition;
  private final ObjectNode request = Json.object().put("kind", "Cron").put("timeZone", "UTC");

  private ScheduleBuilder(String name, PipelogiqApiClient api, boolean ownsApi) {
    this.name = PipelogiqOptions.required(name, "name").trim();
    this.api = api;
    this.ownsApi = ownsApi;
    definition = PipelineBuilder.create(this.name, api);
  }

  public static ScheduleBuilder create(String name, PipelogiqOptions options) {
    return new ScheduleBuilder(name, new PipelogiqApiClient(options), true);
  }

  public static ScheduleBuilder create(String name, PipelogiqApiClient api) {
    return new ScheduleBuilder(name, api, false);
  }

  public ScheduleBuilder cron(String expression) {
    return cron(expression, "UTC");
  }

  public ScheduleBuilder cron(String expression, String zone) {
    expression = PipelogiqOptions.required(expression, "expression").trim();
    ZoneId.of(PipelogiqOptions.required(zone, "timeZone"));
    if (!expression.startsWith("@") && expression.split("\\s+").length != 5)
      throw new IllegalArgumentException("Cron requires five fields without seconds");
    clearTrigger();
    request.put("kind", "Cron").put("cronExpression", expression).put("timeZone", zone);
    return this;
  }

  public ScheduleBuilder every(Duration interval) {
    int seconds = wholeSeconds(interval, 10, Integer.MAX_VALUE);
    clearTrigger();
    request.put("kind", "Interval").put("intervalSeconds", seconds);
    return this;
  }

  public ScheduleBuilder runOnceAt(Instant instant) {
    if (!Objects.requireNonNull(instant).isAfter(Instant.now()))
      throw new IllegalArgumentException("Run time must be in the future");
    clearTrigger();
    request.put("kind", "Once").put("runAt", instant.toString());
    return this;
  }

  private void clearTrigger() {
    request.remove(List.of("cronExpression", "intervalSeconds", "runAt"));
  }

  public ScheduleBuilder overlapPolicy(String policy) {
    if (!List.of("Skip", "Queue", "Replace", "Allow").contains(policy))
      throw new IllegalArgumentException("Unknown overlap policy");
    request.put("overlapPolicy", policy);
    return this;
  }

  public ScheduleBuilder overlapPolicy(OverlapPolicy policy) {
    return overlapPolicy(Objects.requireNonNull(policy).wireValue());
  }

  public ScheduleBuilder catchup(CatchupPolicy policy) {
    return catchup(policy, null);
  }

  public ScheduleBuilder catchup(CatchupPolicy policy, Integer max) {
    return catchup(Objects.requireNonNull(policy).wireValue(), max);
  }

  public ScheduleBuilder catchup(String policy, Integer max) {
    if (!List.of("None", "One", "All").contains(policy))
      throw new IllegalArgumentException("Unknown catch-up policy");
    if (max != null && (max < 1 || max > 1000))
      throw new IllegalArgumentException("Catch-up maximum must be 1..1000");
    request.put("catchupPolicy", policy);
    if (max != null) request.put("catchupMax", max);
    else request.remove("catchupMax");
    return this;
  }

  public ScheduleBuilder jitter(Duration jitter) {
    request.put("jitterSeconds", wholeSeconds(jitter, 0, 3600));
    return this;
  }

  public ScheduleBuilder withAction(String name, String handler) {
    return withAction(name, handler, null, null);
  }

  public ScheduleBuilder withAction(String name, String handler, Object input) {
    return withAction(name, handler, input, null);
  }

  public ScheduleBuilder withAction(String name, String handler, StageOptions options) {
    return withAction(name, handler, null, options);
  }

  public ScheduleBuilder withAction(
      String name, String handler, Object input, StageOptions options) {
    definition.withAction(name, handler, input, options);
    return this;
  }

  public ScheduleBuilder withAction(
      String name, Class<?> handler, Object input, StageOptions options) {
    return withAction(name, PipelineBuilder.handlerName(handler), input, options);
  }

  public ScheduleBuilder withAction(String name, Class<?> handler, Object input) {
    return withAction(name, handler, input, null);
  }

  public ScheduleBuilder withAction(String name, Class<?> handler) {
    return withAction(name, handler, null, null);
  }

  public ScheduleBuilder withAction(String name, Class<?> handler, StageOptions options) {
    return withAction(name, handler, null, options);
  }

  public ScheduleBuilder withAction(Class<?> handler) {
    return withAction(PipelineBuilder.handlerName(handler), handler, null, null);
  }

  public ScheduleBuilder withAction(Class<?> handler, Object input) {
    return withAction(PipelineBuilder.handlerName(handler), handler, input, null);
  }

  public ScheduleBuilder withAction(Class<?> handler, StageOptions options) {
    return withAction(PipelineBuilder.handlerName(handler), handler, null, options);
  }

  public ScheduleBuilder addStage(StageDefinition stage) {
    definition.addStage(stage);
    return this;
  }

  public ScheduleBuilder asEvent(String name, Class<?> handler) {
    return asEvent(name, PipelineBuilder.handlerName(handler));
  }

  public ScheduleBuilder asEvent(String name, String handler) {
    definition.asEvent(name, handler);
    return this;
  }

  public ScheduleBuilder addLabel(String k, String v) {
    definition.addLabel(k, v);
    return this;
  }

  public ScheduleBuilder addContextItem(String k, Object v) {
    definition.addContextItem(k, v);
    return this;
  }

  public ScheduleBuilder addSensitiveContextItem(String k, Object v) {
    definition.addSensitiveContextItem(k, v);
    return this;
  }

  public ObjectNode build() {
    if (request.path("kind").asText().equals("Cron") && !request.hasNonNull("cronExpression"))
      throw new IllegalStateException("Call cron, every or runOnceAt first");
    ObjectNode copy = request.deepCopy();
    ObjectNode pipeline = definition.definition();
    var context = Json.MAPPER.createArrayNode();
    pipeline
        .path("pipelineContextItems")
        .forEach(
            item -> {
              String key = item.path("key").asText();
              if (!key.equalsIgnoreCase("traceparent") && !key.equalsIgnoreCase("tracestate"))
                context.add(item);
            });
    pipeline.set("pipelineContextItems", context);
    copy.set("definition", pipeline);
    return copy;
  }

  public JsonNode apply() {
    return api.putSchedule(name, build());
  }

  public CompletableFuture<JsonNode> applyAsync() {
    return api.putScheduleAsync(name, build());
  }

  private static int wholeSeconds(Duration v, int min, int max) {
    if (v == null || v.getNano() != 0 || v.getSeconds() < min || v.getSeconds() > max)
      throw new IllegalArgumentException("Expected whole seconds between " + min + " and " + max);
    return (int) v.getSeconds();
  }

  public void close() {
    if (ownsApi) api.close();
  }
}
