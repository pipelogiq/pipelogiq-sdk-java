package io.pipelogiq.sdk.agent;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.DoubleAdder;
import java.util.concurrent.atomic.LongAdder;

/**
 * Same instrument names as .NET. Supply a sink to bind counters/histograms to your metrics
 * collector.
 */
public final class MetricsLifecycleObserver implements LifecycleObserver {
  public enum Kind {
    COUNTER,
    HISTOGRAM
  }

  @FunctionalInterface
  public interface Sink {
    void record(String instrument, Kind kind, double value, Map<String, String> tags);
  }

  public record Measurement(
      String instrument, Kind kind, Map<String, String> tags, long count, double sum) {}

  private record Key(String name, Kind kind, Map<String, String> tags) {}

  private static final class Aggregate {
    final LongAdder count = new LongAdder();
    final DoubleAdder sum = new DoubleAdder();
  }

  private final Map<Key, Aggregate> values = new ConcurrentHashMap<>();
  private final Sink sink;

  public MetricsLifecycleObserver() {
    this(null);
  }

  public MetricsLifecycleObserver(Sink sink) {
    this.sink = sink;
  }

  public List<Measurement> snapshot() {
    return values.entrySet().stream()
        .map(
            e ->
                new Measurement(
                    e.getKey().name,
                    e.getKey().kind,
                    e.getKey().tags,
                    e.getValue().count.sum(),
                    e.getValue().sum.sum()))
        .sorted(Comparator.comparing(Measurement::instrument))
        .toList();
  }

  @Override
  public void onEvent(String name, Map<String, Object> details) {
    switch (name) {
      case "tool_executed" ->
          record(
              "tool_calls",
              Kind.COUNTER,
              1,
              Map.of(
                  "tool",
                  Objects.toString(details.get("toolName"), ""),
                  "success",
                  Objects.toString(details.get("isSuccess")),
                  "mutating",
                  Objects.toString(details.get("isMutating"))));
      case "approval_requested" -> record("approval_requests", Kind.COUNTER, 1, Map.of());
      case "budget_exceeded" -> record("budget_warnings", Kind.COUNTER, 1, Map.of());
      case "session_completed" -> {
        record("sessions_completed", Kind.COUNTER, 1, Map.of());
        record(
            "session_tool_count", Kind.HISTOGRAM, number(details.get("toolCallCount")), Map.of());
        if (details.get("estimatedCostUsd") != null)
          record(
              "session_cost_usd",
              Kind.HISTOGRAM,
              number(details.get("estimatedCostUsd")),
              Map.of());
      }
      default -> {}
    }
  }

  private void record(String suffix, Kind kind, double value, Map<String, String> tags) {
    String name = "pipelogiq.agent." + suffix;
    Aggregate aggregate =
        values.computeIfAbsent(new Key(name, kind, Map.copyOf(tags)), k -> new Aggregate());
    aggregate.count.increment();
    aggregate.sum.add(value);
    if (sink != null) sink.record(name, kind, value, tags);
  }

  private static double number(Object value) {
    return value == null ? 0 : Double.parseDouble(value.toString());
  }
}
