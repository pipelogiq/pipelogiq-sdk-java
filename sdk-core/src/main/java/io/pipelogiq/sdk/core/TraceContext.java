package io.pipelogiq.sdk.core;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/** W3C propagation with nestable scopes and an optional observability bridge. */
public record TraceContext(String traceparent, String tracestate) {
  private static final ThreadLocal<TraceContext> CURRENT = new ThreadLocal<>();
  private static final List<BridgeRegistration> BRIDGES = new ArrayList<>();

  public TraceContext {
    if (traceparent == null
        || !traceparent.matches("00-[0-9a-f]{32}-[0-9a-f]{16}-[0-9a-f]{2}")
        || traceparent.substring(3, 35).equals("0".repeat(32))
        || traceparent.substring(36, 52).equals("0".repeat(16)))
      throw new IllegalArgumentException("Invalid W3C traceparent");
  }

  public static TraceContext current() {
    TraceContext value = CURRENT.get();
    if (value != null) return value;
    TraceBridge bridge = bridge();
    if (bridge != null)
      try {
        return bridge.current();
      } catch (RuntimeException ignored) {
      }
    return null;
  }

  public static TraceContext create() {
    return child(null);
  }

  private static TraceContext child(TraceContext parent) {
    return new TraceContext(
        "00-"
            + (parent == null ? id() : parent.traceparent.substring(3, 35))
            + "-"
            + id().substring(0, 16)
            + "-"
            + (parent == null ? "01" : parent.traceparent.substring(53)),
        parent == null ? null : parent.tracestate);
  }

  private static String id() {
    return UUID.randomUUID().toString().replace("-", "");
  }

  /**
   * Installs a process-wide bridge until closed. Nested registrations restore the previous bridge.
   */
  public static synchronized BridgeRegistration installBridge(TraceBridge bridge) {
    var registration = new BridgeRegistration(Objects.requireNonNull(bridge));
    BRIDGES.add(registration);
    return registration;
  }

  private static synchronized TraceBridge bridge() {
    return BRIDGES.isEmpty() ? null : BRIDGES.get(BRIDGES.size() - 1).bridge;
  }

  public static final class BridgeRegistration implements AutoCloseable {
    private final TraceBridge bridge;

    private BridgeRegistration(TraceBridge bridge) {
      this.bridge = bridge;
    }

    public void close() {
      synchronized (TraceContext.class) {
        BRIDGES.remove(this);
      }
    }
  }

  /** Starts a real bridge span, or a propagation-only child when no bridge is installed. */
  public static Scope startSpan(String name, TraceContext parent) {
    Objects.requireNonNull(name, "name");
    if (parent == null) parent = current();
    TraceBridge bridge = bridge();
    TraceBridge.Span span = null;
    if (bridge != null)
      try {
        span = bridge.startSpan(name, parent);
      } catch (RuntimeException ignored) {
      }
    TraceContext context = null;
    if (span != null)
      try {
        context = span.context();
      } catch (RuntimeException ignored) {
      }
    if (context == null) {
      if (span != null)
        try {
          span.close();
        } catch (RuntimeException ignored) {
        }
      span = null;
      context = child(parent);
    }
    return enter(context, span);
  }

  /** Activates this existing context without creating a duplicate span. */
  public Scope makeCurrent() {
    TraceBridge bridge = bridge();
    TraceBridge.Span activation = null;
    if (bridge != null)
      try {
        activation = bridge.activate(this);
      } catch (RuntimeException ignored) {
      }
    return enter(this, activation);
  }

  /** Starts a child of this context; use the scope context for downstream propagation. */
  public Scope makeCurrent(String spanName) {
    return startSpan(spanName, this);
  }

  private static Scope enter(TraceContext value, TraceBridge.Span span) {
    TraceContext previous = CURRENT.get();
    CURRENT.set(value);
    return new Scope(previous, value, Thread.currentThread(), span);
  }

  public static final class Scope implements AutoCloseable {
    private final TraceContext previous;
    private final TraceContext context;
    private final Thread thread;
    private final TraceBridge.Span span;
    private boolean closed;

    private Scope(
        TraceContext previous, TraceContext context, Thread thread, TraceBridge.Span span) {
      this.previous = previous;
      this.context = context;
      this.thread = thread;
      this.span = span;
    }

    public TraceContext context() {
      return context;
    }

    public void recordError(Throwable error) {
      if (!closed && span != null)
        try {
          span.recordError(error);
        } catch (RuntimeException ignored) {
        }
    }

    public void recordFailure(String errorCode) {
      if (!closed && span != null)
        try {
          span.recordFailure(errorCode);
        } catch (RuntimeException ignored) {
        }
    }

    public void close() {
      if (Thread.currentThread() != thread)
        throw new IllegalStateException("Trace scope must close on its owning thread");
      if (!closed) {
        closed = true;
        try {
          if (span != null) span.close();
        } catch (RuntimeException ignored) {
        } finally {
          if (previous == null) CURRENT.remove();
          else CURRENT.set(previous);
        }
      }
    }
  }
}
