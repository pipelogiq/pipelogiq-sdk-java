package io.pipelogiq.sdk.core.execution;

import java.util.Objects;

/**
 * One handler invocation and its owned resources. An external container can supply its invocation
 * scope as the cleanup resource; this SDK does not create a dependency injection container.
 */
public final class StageScope<T> implements AutoCloseable {
  private final StageHandler<T> handler;
  private final AutoCloseable cleanup;
  private boolean closed;

  private StageScope(StageHandler<T> handler, AutoCloseable cleanup) {
    this.handler = Objects.requireNonNull(handler, "handler");
    this.cleanup = Objects.requireNonNull(cleanup, "cleanup");
  }

  /** Closes this handler after execution if it implements AutoCloseable. */
  public static <T> StageScope<T> owned(StageHandler<T> handler) {
    return new StageScope<>(
        handler, handler instanceof AutoCloseable closeable ? closeable : () -> {});
  }

  /**
   * Closes only the supplied scope. That scope owns the handler and all invocation dependencies;
   * the SDK must not independently close a handler already disposed by the scope.
   */
  public static <T> StageScope<T> scoped(StageHandler<T> handler, AutoCloseable scope) {
    return new StageScope<>(handler, scope);
  }

  /** Leaves the handler and its dependencies caller-owned. */
  public static <T> StageScope<T> borrowed(StageHandler<T> handler) {
    return new StageScope<>(handler, () -> {});
  }

  public StageHandler<T> handler() {
    return handler;
  }

  @Override
  public synchronized void close() throws Exception {
    if (!closed) {
      closed = true;
      cleanup.close();
    }
  }
}
