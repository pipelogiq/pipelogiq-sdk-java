package io.pipelogiq.sdk.agent.store;

import io.pipelogiq.sdk.agent.model.ConversationTurn;
import java.time.*;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/** Last-write-wins session storage; reads do not extend the save-based TTL. */
public final class InMemorySessionStore implements AgentSessionStore {
  private record Entry(List<ConversationTurn> history, Instant savedAt) {}

  private final Map<String, Entry> sessions = new ConcurrentHashMap<>();
  private final Duration ttl;
  private final Clock clock;

  public InMemorySessionStore() {
    this(Duration.ofHours(2), Clock.systemUTC());
  }

  public InMemorySessionStore(Duration ttl) {
    this(ttl, Clock.systemUTC());
  }

  public InMemorySessionStore(Duration ttl, Clock clock) {
    if (ttl.isNegative() || ttl.isZero())
      throw new IllegalArgumentException("TTL must be positive");
    this.ttl = ttl;
    this.clock = clock;
  }

  public List<ConversationTurn> load(String id) {
    Entry e = sessions.get(id);
    if (e == null) return null;
    if (!clock.instant().isBefore(e.savedAt.plus(ttl))) {
      sessions.remove(id, e);
      return null;
    }
    return new ArrayList<>(e.history);
  }

  public void save(String id, List<ConversationTurn> history) {
    sessions.put(id, new Entry(List.copyOf(history), clock.instant()));
  }

  public void clear(String id) {
    sessions.remove(id);
  }
}
