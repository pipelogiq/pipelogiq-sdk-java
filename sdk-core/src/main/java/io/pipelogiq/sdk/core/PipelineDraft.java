package io.pipelogiq.sdk.core;

import io.pipelogiq.sdk.core.api.PipelogiqApiClient;
import io.pipelogiq.sdk.core.builders.PipelineBuilder;
import io.pipelogiq.sdk.core.builders.StageOptions;
import io.pipelogiq.sdk.core.client.*;
import java.util.concurrent.CompletableFuture;

/** Fluent pipeline definition. The owning client is reused; drafts need no close call. */
public final class PipelineDraft {
  private final PipelogiqClient client;
  private final PipelineBuilder builder;

  PipelineDraft(PipelogiqClient client, String name) {
    this.client = client;
    builder = PipelineBuilder.create(name, client.api());
  }

  public PipelineDraft idempotencyKey(String key) {
    builder.withIdempotencyKey(key);
    return this;
  }

  public PipelineDraft label(String key, String value) {
    builder.addLabel(key, value);
    return this;
  }

  public PipelineDraft context(String key, Object value) {
    builder.addContextItem(key, value);
    return this;
  }

  public PipelineDraft sensitiveContext(String key, Object value) {
    builder.addSensitiveContextItem(key, value);
    return this;
  }

  public PipelineDraft stage(StageDefinition stage) {
    builder.addStage(stage);
    return this;
  }

  public PipelineDraft stage(Class<?> handler) {
    return stage(StageDefinition.of(handler));
  }

  public PipelineDraft stage(Class<?> handler, Object input) {
    return stage(StageDefinition.of(handler, input));
  }

  public PipelineDraft stage(Class<?> handler, StageOptions options) {
    return stage(StageDefinition.of(handler, null, options));
  }

  public PipelineDraft stage(Class<?> handler, Object input, StageOptions options) {
    return stage(StageDefinition.of(handler, input, options));
  }

  public PipelineDraft stage(String name, Class<?> handler, Object input) {
    return stage(name, handler, input, null);
  }

  public PipelineDraft stage(String name, Class<?> handler, Object input, StageOptions options) {
    return stage(StageDefinition.of(name, handler, input, options));
  }

  public <T> PipelineDraft stage(StageRef<T> handler, T input) {
    return stage(StageDefinition.of(handler, input));
  }

  public PipelineDraft stage(StageRef<Void> handler) {
    return stage(StageDefinition.of(handler));
  }

  public PipelineDraft stage(StageRef<Void> handler, StageOptions options) {
    return stage(handler.name(), handler, null, options);
  }

  public <T> PipelineDraft stage(StageRef<T> handler, T input, StageOptions options) {
    return stage(handler.name(), handler, input, options);
  }

  public <T> PipelineDraft stage(String name, StageRef<T> handler, T input) {
    return stage(name, handler, input, null);
  }

  public <T> PipelineDraft stage(String name, StageRef<T> handler, T input, StageOptions options) {
    return stage(StageDefinition.of(name, handler, input, options));
  }

  public PipelineDraft event(String name, Class<?> handler) {
    return stage(StageDefinition.event(name, handler));
  }

  public PipelineDraft event(String name, StageRef<Void> handler) {
    return stage(StageDefinition.event(name, handler));
  }

  /** Snapshots the business definition without credentials and request idempotency. */
  public PipelineDefinition definition() {
    return new PipelineDefinition(builder.definition());
  }

  public PipelineResponse send() {
    return PipelogiqApiClient.await(sendAsync());
  }

  public CompletableFuture<PipelineResponse> sendAsync() {
    return client.execute(builder::sendAsync, PipelineResponse::new);
  }
}
