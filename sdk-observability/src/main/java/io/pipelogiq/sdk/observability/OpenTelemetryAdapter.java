package io.pipelogiq.sdk.observability;

import io.opentelemetry.api.OpenTelemetry;
import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.api.metrics.*;
import io.opentelemetry.api.trace.*;
import io.opentelemetry.context.Context;
import io.opentelemetry.context.Scope;
import io.pipelogiq.sdk.agent.MetricsLifecycleObserver;
import io.pipelogiq.sdk.core.TraceBridge;
import io.pipelogiq.sdk.core.TraceContext;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Bridges to an application-owned OpenTelemetry instance; it never installs exporters or shuts it
 * down.
 */
public final class OpenTelemetryAdapter implements TraceBridge, MetricsLifecycleObserver.Sink {
  private final Tracer tracer;
  private final Meter meter;
  private final Map<String, DoubleCounter> counters = new ConcurrentHashMap<>();
  private final Map<String, DoubleHistogram> histograms = new ConcurrentHashMap<>();

  public OpenTelemetryAdapter(OpenTelemetry telemetry) {
    Objects.requireNonNull(telemetry, "telemetry");
    tracer = telemetry.getTracer("io.pipelogiq.sdk");
    meter = telemetry.getMeter("io.pipelogiq.sdk");
  }

  /**
   * Installs tracing until closed. Agent metrics are enabled separately through metricsObserver().
   */
  public TraceContext.BridgeRegistration install() {
    return TraceContext.installBridge(this);
  }

  public MetricsLifecycleObserver metricsObserver() {
    return new MetricsLifecycleObserver(this);
  }

  @Override
  public TraceContext current() {
    var context = io.opentelemetry.api.trace.Span.current().getSpanContext();
    return context.isValid() ? wire(context) : null;
  }

  @Override
  public TraceBridge.Span startSpan(String name, TraceContext parent) {
    Context upstream = parent == null ? Context.current() : remote(parent);
    var span =
        tracer.spanBuilder(name).setParent(upstream).setSpanKind(SpanKind.CONSUMER).startSpan();
    Scope scope = span.makeCurrent();
    return new TraceBridge.Span() {
      public TraceContext context() {
        return wire(span.getSpanContext());
      }

      public void recordError(Throwable error) {
        // Error messages and stack traces can contain credentials or payloads; record only the
        // type.
        span.setAttribute("error.type", error.getClass().getName());
        span.setStatus(StatusCode.ERROR);
      }

      public void recordFailure(String errorCode) {
        span.setAttribute("pipelogiq.error_code", errorCode);
        span.setStatus(StatusCode.ERROR);
      }

      public void close() {
        try {
          scope.close();
        } finally {
          span.end();
        }
      }
    };
  }

  @Override
  public TraceBridge.Span activate(TraceContext context) {
    Scope scope = remote(context).makeCurrent();
    return new TraceBridge.Span() {
      public TraceContext context() {
        return context;
      }

      public void close() {
        scope.close();
      }
    };
  }

  @Override
  public void record(
      String instrument,
      MetricsLifecycleObserver.Kind kind,
      double value,
      Map<String, String> tags) {
    var attributes = Attributes.builder();
    tags.forEach(attributes::put);
    if (kind == MetricsLifecycleObserver.Kind.COUNTER)
      counters
          .computeIfAbsent(instrument, key -> meter.counterBuilder(key).ofDoubles().build())
          .add(value, attributes.build());
    else
      histograms
          .computeIfAbsent(instrument, key -> meter.histogramBuilder(key).build())
          .record(value, attributes.build());
  }

  private static Context remote(TraceContext context) {
    String parent = context.traceparent();
    var state = TraceState.builder();
    if (context.tracestate() != null && !context.tracestate().isBlank()) {
      String[] entries = context.tracestate().split(",");
      for (int index = entries.length - 1; index >= 0; index--) {
        String[] item = entries[index].trim().split("=", 2);
        if (item.length == 2) state.put(item[0].trim(), item[1].trim());
      }
    }
    var span =
        SpanContext.createFromRemoteParent(
            parent.substring(3, 35),
            parent.substring(36, 52),
            TraceFlags.fromHex(parent, 53),
            state.build());
    return Context.current().with(io.opentelemetry.api.trace.Span.wrap(span));
  }

  private static TraceContext wire(SpanContext context) {
    var state = new StringBuilder();
    context
        .getTraceState()
        .forEach(
            (key, value) -> {
              if (!state.isEmpty()) state.append(',');
              state.append(key).append('=').append(value);
            });
    return new TraceContext(
        "00-"
            + context.getTraceId()
            + "-"
            + context.getSpanId()
            + "-"
            + context.getTraceFlags().asHex(),
        state.isEmpty() ? null : state.toString());
  }
}
