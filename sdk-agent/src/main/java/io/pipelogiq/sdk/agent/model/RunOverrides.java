package io.pipelogiq.sdk.agent.model;

import io.pipelogiq.sdk.agent.AgentOptions.CriticMode;
import io.pipelogiq.sdk.agent.llm.*;
import java.util.Map;

/** Safe routing hints only; credentials and URLs belong on the worker. */
public record RunOverrides(CriticMode criticMode, Map<Step, Route> stepRouter) {
  public RunOverrides {
    stepRouter = stepRouter == null ? Map.of() : Map.copyOf(stepRouter);
  }
}
