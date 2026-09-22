package io.pipelogiq.sdk.agent.store;

import io.pipelogiq.sdk.agent.AgentRuntime;

/** A pair of session/memory stores with explicit shared-resource ownership. */
public interface AgentStores extends AutoCloseable {
  AgentSessionStore sessions();

  AgentMemoryStore memory();

  default AgentRuntime attachTo(AgentRuntime runtime) {
    return runtime.sessions(sessions()).memory(memory());
  }

  @Override
  void close();
}
