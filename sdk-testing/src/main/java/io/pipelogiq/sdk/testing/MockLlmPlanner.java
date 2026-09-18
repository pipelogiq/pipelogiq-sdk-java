package io.pipelogiq.sdk.testing;

import io.pipelogiq.sdk.agent.Planner;
import io.pipelogiq.sdk.agent.model.*;
import io.pipelogiq.sdk.core.Json;
import java.util.*;
import java.util.concurrent.CancellationException;

/** Deterministic planner for tests. This is never a production provider fallback. */
public final class MockLlmPlanner implements Planner {
  private final Deque<Decision> steps = new ArrayDeque<>();
  private final List<Invocation> invocations = new ArrayList<>();
  private String response = "Mock response.";
  private Plan plan;
  private boolean strict;

  public record Invocation(String operation, Request request) {}

  public synchronized MockLlmPlanner enqueue(Decision decision) {
    steps.addLast(copy(Objects.requireNonNull(decision), Decision.class));
    return this;
  }

  public synchronized MockLlmPlanner plan(Plan value) {
    plan = copy(value, Plan.class);
    return this;
  }

  public synchronized MockLlmPlanner synthesizedResponse(String value) {
    response = Objects.requireNonNull(value);
    return this;
  }

  /** Strict mode fails instead of implicitly finishing when the think script is exhausted. */
  public synchronized MockLlmPlanner strict(boolean value) {
    strict = value;
    return this;
  }

  public synchronized int remainingSteps() {
    return steps.size();
  }

  public synchronized List<Invocation> invocations() {
    return List.copyOf(invocations);
  }

  public synchronized void assertExhausted() {
    if (!steps.isEmpty()) throw new AssertionError("Unused scripted think steps: " + steps.size());
  }

  public synchronized MockLlmPlanner fork() {
    var copy = new MockLlmPlanner().synthesizedResponse(response).strict(strict);
    copy.plan = copy(plan, Plan.class);
    steps.forEach(copy::enqueue);
    return copy;
  }

  @Override
  public synchronized Plan plan(Request request) {
    check(request);
    invocations.add(new Invocation("plan", request));
    return plan == null ? new Plan(List.of(), "Mock direct answer.", null) : copy(plan, Plan.class);
  }

  @Override
  public synchronized Decision think(Request request) {
    check(request);
    invocations.add(new Invocation("think", request));
    if (!steps.isEmpty()) return steps.removeFirst();
    if (strict) throw new IllegalStateException("No scripted think decision remains");
    return Decision.done("Mock agent completed all scripted steps.");
  }

  @Override
  public synchronized TextResult synthesize(Request request) {
    check(request);
    invocations.add(new Invocation("synthesize", request));
    return new TextResult(response, null);
  }

  private static void check(Request request) {
    if (Thread.currentThread().isInterrupted())
      throw new CancellationException("Planner interrupted");
    if (request.context() != null) request.context().throwIfCancelled();
  }

  private static <T> T copy(T value, Class<T> type) {
    return value == null ? null : Json.read(Json.write(value), type);
  }
}
