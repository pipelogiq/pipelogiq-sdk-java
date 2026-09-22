package io.pipelogiq.sdk.core;

import com.fasterxml.jackson.databind.JsonNode;
import io.pipelogiq.sdk.core.api.PipelogiqApiClient;
import io.pipelogiq.sdk.core.client.LogLevel;
import io.pipelogiq.sdk.core.client.StageRef;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.*;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * Application-scoped, typed producer API. Reuse one client for pipelines and schedules. A client
 * created from options owns its transport; a supplied low-level client remains caller-owned.
 */
public final class PipelogiqClient implements AutoCloseable {
  private final PipelogiqApiClient api;
  private final boolean ownsApi;
  private final Set<CompletableFuture<?>> pending = ConcurrentHashMap.newKeySet();
  private final ScheduledThreadPoolExecutor timer;
  private final PipelineOperations pipelines;
  private final StageOperations stages;
  private final ScheduleOperations schedules;
  private volatile boolean closed;

  public PipelogiqClient(PipelogiqOptions options) {
    this(new PipelogiqApiClient(options), true);
  }

  public PipelogiqClient(PipelogiqApiClient api) {
    this(api, false);
  }

  private PipelogiqClient(PipelogiqApiClient api, boolean ownsApi) {
    this.api = Objects.requireNonNull(api);
    this.ownsApi = ownsApi;
    timer =
        new ScheduledThreadPoolExecutor(
            1,
            runnable -> {
              Thread thread = new Thread(runnable, "pipelogiq-client-timer");
              thread.setDaemon(true);
              return thread;
            });
    timer.setRemoveOnCancelPolicy(true);
    pipelines = new PipelineOperations(this);
    stages = new StageOperations(this);
    schedules = new ScheduleOperations(this);
  }

  public PipelineDraft pipeline(String name) {
    ensureOpen();
    return new PipelineDraft(this, name);
  }

  public ScheduleDraft schedule(String name) {
    ensureOpen();
    return new ScheduleDraft(this, name);
  }

  public PipelineDraft event(String name, Class<?> handler) {
    return pipeline(name).event(name, handler);
  }

  public PipelineDraft event(String name, StageRef<Void> handler) {
    return pipeline(name).event(name, handler);
  }

  public LogDraft log(LogLevel level, String message) {
    ensureOpen();
    return new LogDraft(this, level, message);
  }

  public PipelineOperations pipelines() {
    ensureOpen();
    return pipelines;
  }

  public StageOperations stages() {
    ensureOpen();
    return stages;
  }

  public ScheduleOperations schedules() {
    ensureOpen();
    return schedules;
  }

  PipelogiqApiClient api() {
    return api;
  }

  ScheduledExecutorService timer() {
    return timer;
  }

  void ensureOpen() {
    if (closed) throw new IllegalStateException("Pipelogiq client is closed");
  }

  <T> CompletableFuture<T> execute(
      Supplier<CompletableFuture<JsonNode>> request, Function<JsonNode, T> decode) {
    ensureOpen();
    return track(PipelogiqApiClient.mapCancellable(request.get(), decode));
  }

  <T> CompletableFuture<T> track(CompletableFuture<T> operation) {
    pending.add(operation);
    operation.whenComplete((value, error) -> pending.remove(operation));
    if (closed) operation.cancel(true);
    return operation;
  }

  /**
   * Cancels this facade's outstanding requests and waits. It never cancels a durable server
   * pipeline.
   */
  @Override
  public void close() {
    closed = true;
    pending.forEach(operation -> operation.cancel(true));
    timer.shutdownNow();
    if (ownsApi) api.close();
  }
}
