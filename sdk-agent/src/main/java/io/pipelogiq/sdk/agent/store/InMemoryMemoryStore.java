package io.pipelogiq.sdk.agent.store;

import io.pipelogiq.sdk.agent.model.MemoryEntry;
import java.util.*;

public final class InMemoryMemoryStore implements AgentMemoryStore {
  private final Map<String, List<MemoryEntry>> entries = new HashMap<>();

  public synchronized List<MemoryEntry> recall(String id, String query, int max) {
    if (max < 0) throw new IllegalArgumentException("maxEntries must not be negative");
    String[] words =
        Arrays.stream(query.toLowerCase(Locale.ROOT).split(" "))
            .map(String::strip)
            .filter(w -> !w.isEmpty())
            .toArray(String[]::new);
    return entries.getOrDefault(id, List.of()).stream()
        .map(
            e -> {
              long hits =
                  Arrays.stream(words)
                      .filter(w -> !w.isEmpty() && e.content().toLowerCase(Locale.ROOT).contains(w))
                      .count();
              return e.withScore(words.length == 0 ? 0 : (float) hits / words.length);
            })
        .sorted(
            Comparator.comparing(MemoryEntry::relevanceScore)
                .reversed()
                .thenComparing(MemoryEntry::storedAt, Comparator.reverseOrder()))
        .limit(max)
        .toList();
  }

  public synchronized void store(MemoryEntry e) {
    entries.computeIfAbsent(e.sessionId(), k -> new ArrayList<>()).add(e);
  }

  public synchronized void clearSession(String id) {
    entries.remove(id);
  }
}
