package io.pipelogiq.sdk.agent.store;

import io.pipelogiq.sdk.agent.model.MemoryEntry;
import java.util.List;

public interface AgentMemoryStore extends AutoCloseable {
  List<MemoryEntry> recall(String sessionId, String query, int maxEntries);

  void store(MemoryEntry entry);

  void clearSession(String sessionId);

  default List<MemoryEntry> recall(String sessionId, String query) {
    return recall(sessionId, query, 5);
  }

  @Override
  default void close() {}
}
