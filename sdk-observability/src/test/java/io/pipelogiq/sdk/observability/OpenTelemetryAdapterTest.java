package io.pipelogiq.sdk.observability;

import static org.junit.jupiter.api.Assertions.*;

import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.sdk.OpenTelemetrySdk;
import io.opentelemetry.sdk.metrics.SdkMeterProvider;
import io.opentelemetry.sdk.testing.exporter.InMemoryMetricReader;
import io.opentelemetry.sdk.testing.exporter.InMemorySpanExporter;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.export.SimpleSpanProcessor;
import io.pipelogiq.sdk.core.*;
import io.pipelogiq.sdk.core.builders.PipelineBuilder;
import io.pipelogiq.sdk.core.execution.*;
import java.util.Map;
import org.junit.jupiter.api.Test;

class OpenTelemetryAdapterTest {
  @Test
  void pipelineCapturesExternalTraceAndWorkerExportsLinkedSpan() {
    var exporter = InMemorySpanExporter.create();
    try (var provider =
        SdkTracerProvider.builder()
            .addSpanProcessor(SimpleSpanProcessor.create(exporter))
            .build()) {
      var telemetry = OpenTelemetrySdk.builder().setTracerProvider(provider).build();
      var adapter = new OpenTelemetryAdapter(telemetry);
      var parent = telemetry.getTracer("application").spanBuilder("request").startSpan();
      try (var installation = adapter.install();
          var scope = parent.makeCurrent()) {
        assertEquals(
            parent.getSpanContext().getTraceId(),
            TraceContext.current().traceparent().substring(3, 35));
        var options =
            PipelogiqOptions.builder().apiUrl("http://fixture.invalid").apiKey("fixture").build();
        try (var pipeline =
            PipelineBuilder.create("test", options).withAction("task", "Task", null)) {
          var payload = pipeline.build();
          assertTrue(
              payload
                  .path("pipelineContextItems")
                  .toString()
                  .contains(parent.getSpanContext().getTraceId()));
        }
        var registry = new HandlerRegistry();
        registry.registerInstance(
            "Task",
            Void.class,
            (input, context) -> {
              assertEquals(context.traceparent(), TraceContext.current().traceparent());
              assertEquals(
                  context.traceparent().substring(36, 52),
                  io.opentelemetry.api.trace.Span.current().getSpanContext().getSpanId());
              return StageResult.validationError("invalid");
            });
        var result =
            registry.execute(
                Json.object()
                    .put("stageHandlerName", "Task")
                    .put("pipelineId", 1)
                    .put("stageId", 2)
                    .put("traceparent", TraceContext.current().traceparent()));
        assertFalse(result.path("isSuccess").asBoolean());
        assertEquals(
            parent.getSpanContext().getSpanId(),
            io.opentelemetry.api.trace.Span.current().getSpanContext().getSpanId());
      } finally {
        parent.end();
      }
      var child =
          exporter.getFinishedSpanItems().stream()
              .filter(span -> span.getName().equals("pipelogiq.stage"))
              .findFirst()
              .orElseThrow();
      assertEquals(parent.getSpanContext().getTraceId(), child.getTraceId());
      assertEquals(parent.getSpanContext().getSpanId(), child.getParentSpanId());
      assertEquals(StatusCode.ERROR, child.getStatus().getStatusCode());
      assertNull(TraceContext.current());
    }
  }

  @Test
  void agentMetricsBecomeRealOtelCountersAndHistograms() {
    var reader = InMemoryMetricReader.create();
    try (var provider = SdkMeterProvider.builder().registerMetricReader(reader).build()) {
      var telemetry = OpenTelemetrySdk.builder().setMeterProvider(provider).build();
      var observer = new OpenTelemetryAdapter(telemetry).metricsObserver();
      observer.onEvent(
          "tool_executed", Map.of("toolName", "stock", "isSuccess", true, "isMutating", false));
      observer.onEvent("session_completed", Map.of("toolCallCount", 3, "estimatedCostUsd", 0.25));
      var metrics = reader.collectAllMetrics();
      var calls =
          metrics.stream()
              .filter(metric -> metric.getName().equals("pipelogiq.agent.tool_calls"))
              .findFirst()
              .orElseThrow();
      assertEquals(1.0, calls.getDoubleSumData().getPoints().iterator().next().getValue());
      var cost =
          metrics.stream()
              .filter(metric -> metric.getName().equals("pipelogiq.agent.session_cost_usd"))
              .findFirst()
              .orElseThrow();
      assertEquals(0.25, cost.getHistogramData().getPoints().iterator().next().getSum());
    }
  }

  @Test
  void nestedInstallationsRestorePreviousBridgeAndOutOfOrderCloseDoesNotResurrectIt() {
    var exporter = InMemorySpanExporter.create();
    try (var provider =
        SdkTracerProvider.builder()
            .addSpanProcessor(SimpleSpanProcessor.create(exporter))
            .build()) {
      var telemetry = OpenTelemetrySdk.builder().setTracerProvider(provider).build();
      var adapter = new OpenTelemetryAdapter(telemetry);
      var first = adapter.install();
      var second = adapter.install();
      first.close();
      try (var span = TraceContext.startSpan("active", null)) {
        span.recordFailure("EXPECTED");
      }
      second.close();
      try (var ignored = TraceContext.startSpan("inactive", null)) {}
      assertEquals(1, exporter.getFinishedSpanItems().size());
      assertEquals("active", exporter.getFinishedSpanItems().get(0).getName());
    }
  }
}
