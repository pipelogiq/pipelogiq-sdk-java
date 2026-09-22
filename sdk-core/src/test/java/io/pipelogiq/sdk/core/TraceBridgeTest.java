package io.pipelogiq.sdk.core;

import static org.junit.jupiter.api.Assertions.*;

import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class TraceBridgeTest {
  @Test
  void faultyTelemetryDoesNotBreakPropagationExecutionOrScopeRestoration() {
    TraceBridge broken =
        new TraceBridge() {
          public TraceContext current() {
            throw new IllegalStateException("telemetry failure");
          }

          public Span activate(TraceContext context) {
            throw new IllegalStateException("telemetry failure");
          }

          public Span startSpan(String name, TraceContext parent) {
            return new Span() {
              public TraceContext context() {
                return TraceContext.create();
              }

              public void recordError(Throwable error) {
                throw new IllegalStateException("telemetry failure");
              }

              public void recordFailure(String code) {
                throw new IllegalStateException("telemetry failure");
              }

              public void close() {
                throw new IllegalStateException("telemetry failure");
              }
            };
          }
        };
    var original = TraceContext.create();
    try (var registration = TraceContext.installBridge(broken);
        var prior = original.makeCurrent()) {
      try (var span = TraceContext.startSpan("work", original)) {
        assertNotNull(TraceContext.current());
        assertDoesNotThrow(() -> span.recordError(new Exception("business")));
        assertDoesNotThrow(() -> span.recordFailure("VALIDATION"));
      }
      assertEquals(original, TraceContext.current());
    }
    assertNull(TraceContext.current());
  }

  @Test
  void malformedBridgeSpanIsClosedAndFallsBackToLinkedPropagation() {
    var closed = new AtomicInteger();
    TraceBridge broken =
        new TraceBridge() {
          public TraceContext current() {
            return null;
          }

          public Span activate(TraceContext context) {
            return null;
          }

          public Span startSpan(String name, TraceContext parent) {
            return new Span() {
              public TraceContext context() {
                throw new IllegalArgumentException("bad span");
              }

              public void close() {
                closed.incrementAndGet();
              }
            };
          }
        };
    var parent = TraceContext.create();
    try (var registration = TraceContext.installBridge(broken);
        var span = TraceContext.startSpan("work", parent)) {
      assertEquals(
          parent.traceparent().substring(3, 35), span.context().traceparent().substring(3, 35));
      assertNotEquals(parent.traceparent(), span.context().traceparent());
      assertEquals(1, closed.get());
    }
  }
}
