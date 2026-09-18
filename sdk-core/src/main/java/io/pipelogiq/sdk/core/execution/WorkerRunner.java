package io.pipelogiq.sdk.core.execution;

import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;

public interface WorkerRunner extends AutoCloseable {
  HandlerRegistry registry();

  default <T> WorkerRunner register(
      String name, Class<T> type, Supplier<? extends StageHandler<T>> factory) {
    registry().register(name, type, factory);
    return this;
  }

  default <T> WorkerRunner registerInstance(String name, Class<T> type, StageHandler<T> handler) {
    registry().registerInstance(name, type, handler);
    return this;
  }

  /** Returns the lifetime future; awaitReady waits for the first successful connection. */
  CompletableFuture<Void> start();

  void awaitReady(Duration timeout);

  void stop(Duration gracePeriod);

  @Override
  void close();
}
