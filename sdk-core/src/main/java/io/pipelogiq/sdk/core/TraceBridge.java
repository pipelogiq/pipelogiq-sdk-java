package io.pipelogiq.sdk.core;

/** Optional adapter SPI. Telemetry failures must not change pipeline execution outcomes. */
public interface TraceBridge {
  TraceContext current();

  Span startSpan(String name, TraceContext parent);

  Span activate(TraceContext context);

  interface Span extends AutoCloseable {
    TraceContext context();

    default void recordError(Throwable error) {}

    default void recordFailure(String errorCode) {}

    @Override
    void close();
  }
}
