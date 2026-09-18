package io.pipelogiq.sdk.testing;

import io.pipelogiq.sdk.agent.model.*;
import io.pipelogiq.sdk.core.Json;
import java.util.*;

/** Fluent script reused from the beginning for every harness run. */
public final class AgentTestScenario {
  private final MockLlmPlanner planner;

  public AgentTestScenario(MockLlmPlanner planner) {
    this.planner = Objects.requireNonNull(planner);
  }

  public AgentTestScenario thenCallTool(String name) {
    return thenCallTool(name, Map.of());
  }

  @SuppressWarnings("unchecked")
  public AgentTestScenario thenCallTool(String name, Object parameters) {
    Map<String, Object> values =
        parameters == null ? Map.of() : Json.MAPPER.convertValue(parameters, Map.class);
    planner.enqueue(Decision.call(new ToolCall(name, values, name)));
    return this;
  }

  public AgentTestScenario thenFinishWith(String response) {
    planner.enqueue(Decision.done(response));
    return this;
  }

  public AgentTestScenario thenRequestConfirmation(ToolCall... mutations) {
    planner.enqueue(Decision.confirm(List.of(mutations)));
    return this;
  }

  public AgentTestScenario withSynthesizedResponse(String response) {
    planner.synthesizedResponse(response);
    return this;
  }

  public AgentTestScenario withPlan(ToolCall... calls) {
    planner.plan(new Plan(List.of(calls), null, null));
    return this;
  }

  public AgentTestScenario withDirectAnswer(String answer) {
    planner.plan(new Plan(List.of(), answer, null));
    return this;
  }

  public AgentTestScenario strict() {
    planner.strict(true);
    return this;
  }
}
