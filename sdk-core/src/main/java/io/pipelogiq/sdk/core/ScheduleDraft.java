package io.pipelogiq.sdk.core;

import io.pipelogiq.sdk.core.api.PipelogiqApiClient;
import io.pipelogiq.sdk.core.builders.ScheduleBuilder;
import io.pipelogiq.sdk.core.builders.StageOptions;
import io.pipelogiq.sdk.core.client.*;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.concurrent.CompletableFuture;

/** Typed schedule definition backed by the same server scheduler as ordinary pipelines. */
public final class ScheduleDraft {
  private final PipelogiqClient client;
  private final ScheduleBuilder builder;

  ScheduleDraft(PipelogiqClient client, String name) {
    this.client = client;
    builder = ScheduleBuilder.create(name, client.api());
  }

  public ScheduleDraft cron(String expression) {
    builder.cron(expression);
    return this;
  }

  public ScheduleDraft cron(String expression, String zone) {
    builder.cron(expression, zone);
    return this;
  }

  public ScheduleDraft cron(String expression, ZoneId zone) {
    return cron(expression, zone.getId());
  }

  public ScheduleDraft every(Duration interval) {
    builder.every(interval);
    return this;
  }

  public ScheduleDraft runOnceAt(Instant instant) {
    builder.runOnceAt(instant);
    return this;
  }

  public ScheduleDraft overlapPolicy(OverlapPolicy policy) {
    builder.overlapPolicy(policy);
    return this;
  }

  public ScheduleDraft catchup(CatchupPolicy policy) {
    builder.catchup(policy);
    return this;
  }

  public ScheduleDraft catchup(CatchupPolicy policy, int max) {
    builder.catchup(policy, max);
    return this;
  }

  public ScheduleDraft jitter(Duration jitter) {
    builder.jitter(jitter);
    return this;
  }

  public ScheduleDraft label(String key, String value) {
    builder.addLabel(key, value);
    return this;
  }

  public ScheduleDraft context(String key, Object value) {
    builder.addContextItem(key, value);
    return this;
  }

  public ScheduleDraft sensitiveContext(String key, Object value) {
    builder.addSensitiveContextItem(key, value);
    return this;
  }

  public ScheduleDraft stage(StageDefinition stage) {
    builder.addStage(stage);
    return this;
  }

  public ScheduleDraft stage(Class<?> handler) {
    return stage(StageDefinition.of(handler));
  }

  public ScheduleDraft stage(Class<?> handler, Object input) {
    return stage(StageDefinition.of(handler, input));
  }

  public ScheduleDraft stage(Class<?> handler, StageOptions options) {
    return stage(StageDefinition.of(handler, null, options));
  }

  public ScheduleDraft stage(Class<?> handler, Object input, StageOptions options) {
    return stage(StageDefinition.of(handler, input, options));
  }

  public ScheduleDraft stage(String name, Class<?> handler, Object input) {
    return stage(name, handler, input, null);
  }

  public ScheduleDraft stage(String name, Class<?> handler, Object input, StageOptions options) {
    return stage(StageDefinition.of(name, handler, input, options));
  }

  public <T> ScheduleDraft stage(StageRef<T> handler, T input) {
    return stage(StageDefinition.of(handler, input));
  }

  public ScheduleDraft stage(StageRef<Void> handler) {
    return stage(StageDefinition.of(handler));
  }

  public ScheduleDraft stage(StageRef<Void> handler, StageOptions options) {
    return stage(handler.name(), handler, null, options);
  }

  public <T> ScheduleDraft stage(StageRef<T> handler, T input, StageOptions options) {
    return stage(handler.name(), handler, input, options);
  }

  public <T> ScheduleDraft stage(String name, StageRef<T> handler, T input) {
    return stage(name, handler, input, null);
  }

  public <T> ScheduleDraft stage(String name, StageRef<T> handler, T input, StageOptions options) {
    return stage(StageDefinition.of(name, handler, input, options));
  }

  public ScheduleDraft event(String name, Class<?> handler) {
    return stage(StageDefinition.event(name, handler));
  }

  public ScheduleDraft event(String name, StageRef<Void> handler) {
    return stage(StageDefinition.event(name, handler));
  }

  public ScheduleResponse apply() {
    return PipelogiqApiClient.await(applyAsync());
  }

  public CompletableFuture<ScheduleResponse> applyAsync() {
    return client.execute(builder::applyAsync, ScheduleResponse::new);
  }
}
