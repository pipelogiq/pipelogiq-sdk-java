package io.pipelogiq.sdk.agent.store;

import io.pipelogiq.sdk.agent.model.ConversationTurn;
import java.util.List;

public interface AgentSessionStore extends AutoCloseable {
  List<ConversationTurn> load(String sessionId);

  void save(String sessionId, List<ConversationTurn> history);

  void clear(String sessionId);

  @Override
  default void close() {}
}
