package io.pipelogiq.sdk;

import io.pipelogiq.sdk.core.PipelogiqClient;
import io.pipelogiq.sdk.core.api.PipelogiqApiClient;
import io.pipelogiq.sdk.core.execution.WorkerRunner;
import java.time.Duration;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;

/** Application-owned running worker. Shared clients and external dependencies remain borrowed. */
public final class WorkerHandle implements AutoCloseable {
  private final WorkerRunner runner;
  private final PipelogiqApiClient api;
  private final PipelogiqClient client;
  private final boolean ownsApi;
  private final Duration startupTimeout;
  private final AtomicBoolean closed = new AtomicBoolean();
  private volatile CompletableFuture<Void> lifetime;

  WorkerHandle(
      WorkerRunner runner, PipelogiqApiClient api, boolean ownsApi, Duration startupTimeout) {
    this.runner = runner;
    this.api = api;
    this.client = new PipelogiqClient(api);
    this.ownsApi = ownsApi;
    this.startupTimeout = startupTimeout;
  }

  public WorkerHandle start() {
    synchronized (this) {
      if (closed.get()) throw new IllegalStateException("Worker is closed");
      if (lifetime != null) throw new IllegalStateException("Worker already started");
      try {
        lifetime = runner.start();
      } catch (RuntimeException | Error failure) {
        closeAfterFailure(failure);
        throw failure;
      }
    }
    try {
      runner.awaitReady(startupTimeout);
      if (closed.get()) throw new IllegalStateException("Worker closed during startup");
      return this;
    } catch (RuntimeException | Error failure) {
      closeAfterFailure(failure);
      throw failure;
    }
  }

  private void closeAfterFailure(Throwable failure) {
    try {
      close();
    } catch (RuntimeException | Error cleanup) {
      failure.addSuppressed(cleanup);
    }
  }

  public PipelogiqClient client() {
    return client;
  }

  /** Low-level escape hatch for diagnostics and framework integration. */
  public WorkerRunner runner() {
    return runner;
  }

  public boolean isRunning() {
    var current = lifetime;
    return !closed.get() && current != null && !current.isDone();
  }

  public CompletableFuture<Void> completion() {
    var current = lifetime;
    if (current == null) throw new IllegalStateException("Worker has not started");
    return current.copy();
  }

  public void awaitTermination() {
    try {
      completion().get();
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    } catch (ExecutionException e) {
      throw new IllegalStateException("Pipelogiq worker failed", e.getCause());
    }
  }

  @Override
  public void close() {
    synchronized (this) {
      if (!closed.compareAndSet(false, true)) return;
    }
    // Resource declarations make cleanup failures suppressed without losing a runner failure.
    try (AutoCloseable transport =
            () -> {
              if (ownsApi) api.close();
            };
        PipelogiqClient facade = client) {
      runner.close();
    } catch (RuntimeException | Error failure) {
      throw failure;
    } catch (Exception failure) {
      throw new IllegalStateException("Cannot close Pipelogiq worker resources", failure);
    }
  }
}
