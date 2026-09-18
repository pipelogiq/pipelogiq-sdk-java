package io.pipelogiq.sdk.agent;

import io.pipelogiq.sdk.agent.model.*;

@FunctionalInterface
public interface Critic {
  CriticVerdict review(Planner.Request request, Decision proposal) throws Exception;
}
