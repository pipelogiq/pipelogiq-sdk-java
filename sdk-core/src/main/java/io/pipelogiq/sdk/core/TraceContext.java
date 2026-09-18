package io.pipelogiq.sdk.core;

import java.util.UUID;

/**
 * W3C trace propagation with explicit, nestable thread scopes. Async callers capture and restore
 * explicitly.
 */
public record TraceContext(String traceparent, String tracestate) {
  private static final ThreadLocal<TraceContext> CURRENT = new ThreadLocal<>();

  public TraceContext {
    if (traceparent == null
        || !traceparent.matches("00-[0-9a-f]{32}-[0-9a-f]{16}-[0-9a-f]{2}")
        || traceparent.substring(3, 35).equals("0".repeat(32))
        || traceparent.substring(36, 52).equals("0".repeat(16)))
      throw new IllegalArgumentException("Invalid W3C traceparent");
  }

  public static TraceContext current() {
    return CURRENT.get();
  }

  public static TraceContext create() {
    return new TraceContext(
        "00-"
            + UUID.randomUUID().toString().replace("-", "")
            + "-"
            + UUID.randomUUID().toString().replace("-", "").substring(0, 16)
            + "-01",
        null);
  }

  public Scope makeCurrent() {
    TraceContext previous = CURRENT.get();
    CURRENT.set(this);
    return new Scope(previous, Thread.currentThread());
  }

  public static final class Scope implements AutoCloseable {
    private final TraceContext previous;
    private final Thread thread;
    private boolean closed;

    private Scope(TraceContext previous, Thread thread) {
      this.previous = previous;
      this.thread = thread;
    }

    public void close() {
      if (Thread.currentThread() != thread)
        throw new IllegalStateException("Trace scope must close on its owning thread");
      if (!closed) {
        closed = true;
        if (previous == null) CURRENT.remove();
        else CURRENT.set(previous);
      }
    }
  }
}
