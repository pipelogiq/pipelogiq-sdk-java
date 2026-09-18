package io.pipelogiq.sdk.postgres;

import io.pipelogiq.sdk.agent.model.MemoryEntry;
import io.pipelogiq.sdk.agent.store.AgentMemoryStore;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import javax.sql.DataSource;

/** Shared relational memory. Duplicate IDs are ignored, matching the .NET store. */
public final class PostgresAgentMemoryStore implements AgentMemoryStore {
  private static final String SCHEMA =
      """
      CREATE TABLE IF NOT EXISTS pipelogiq_memory (
        id TEXT PRIMARY KEY, session_id TEXT NOT NULL, category TEXT NOT NULL DEFAULT 'fact',
        content TEXT NOT NULL, stored_at TIMESTAMPTZ NOT NULL DEFAULT now());
      CREATE INDEX IF NOT EXISTS idx_pipelogiq_memory_session ON pipelogiq_memory(session_id);
      """;
  private final DataSource source;
  private final String namespace;

  public PostgresAgentMemoryStore(DataSource source) {
    this(source, null);
  }

  public PostgresAgentMemoryStore(DataSource source, String keyPrefix) {
    this.source = Objects.requireNonNull(source, "source");
    this.namespace = PostgresStoreSupport.namespace(keyPrefix);
  }

  public PostgresAgentMemoryStore(String jdbcUrl, String user, String password) {
    this(PostgresStoreSupport.dataSource(jdbcUrl, user, password));
  }

  public PostgresAgentMemoryStore(String jdbcUrl, String user, String password, String keyPrefix) {
    this(PostgresStoreSupport.dataSource(jdbcUrl, user, password), keyPrefix);
  }

  public PostgresAgentMemoryStore(String jdbcUrl) {
    this(jdbcUrl, null, null);
  }

  private String key(String id) {
    return namespace + Objects.requireNonNull(id, "id");
  }

  public void ensureSchema() {
    PostgresStoreSupport.schema(source, SCHEMA);
  }

  @Override
  public void store(MemoryEntry entry) {
    Objects.requireNonNull(entry, "entry");
    try (Connection connection = source.getConnection();
        var command =
            connection.prepareStatement(
                "INSERT INTO pipelogiq_memory(id,session_id,category,content,stored_at)"
                    + " VALUES(?,?,?,?,?) ON CONFLICT(id) DO NOTHING")) {
      command.setString(1, key(entry.id()));
      command.setString(2, key(entry.sessionId()));
      command.setString(3, entry.category());
      command.setString(4, entry.content());
      command.setObject(5, OffsetDateTime.ofInstant(entry.storedAt(), ZoneOffset.UTC));
      command.executeUpdate();
    } catch (SQLException e) {
      throw new PostgresStoreException("store memory", e);
    }
  }

  @Override
  public List<MemoryEntry> recall(String sessionId, String query, int maxEntries) {
    if (maxEntries < 0) throw new IllegalArgumentException("maxEntries must not be negative");
    if (maxEntries == 0) return List.of();
    Objects.requireNonNull(query, "query");
    var result = new ArrayList<MemoryEntry>();
    try (Connection connection = source.getConnection();
        var command =
            connection.prepareStatement(
                "SELECT id,category,content,stored_at FROM pipelogiq_memory WHERE session_id=?"
                    + " ORDER BY stored_at DESC LIMIT ?")) {
      command.setString(1, key(sessionId));
      command.setInt(2, (int) Math.min((long) maxEntries * 10, Integer.MAX_VALUE));
      try (var rows = command.executeQuery()) {
        while (rows.next()) {
          String id = rows.getString(1);
          String content = rows.getString(3);
          result.add(
              new MemoryEntry(
                  id.substring(namespace.length()),
                  sessionId,
                  rows.getString(2),
                  content,
                  rows.getObject(4, OffsetDateTime.class).toInstant(),
                  PostgresStoreSupport.score(content, query)));
        }
      }
    } catch (SQLException e) {
      throw new PostgresStoreException("recall memory", e);
    }
    return result.stream()
        .sorted(
            Comparator.comparing(MemoryEntry::relevanceScore)
                .reversed()
                .thenComparing(MemoryEntry::storedAt, Comparator.reverseOrder()))
        .limit(maxEntries)
        .toList();
  }

  @Override
  public void clearSession(String sessionId) {
    try (Connection connection = source.getConnection();
        var command =
            connection.prepareStatement("DELETE FROM pipelogiq_memory WHERE session_id=?")) {
      command.setString(1, key(sessionId));
      command.executeUpdate();
    } catch (SQLException e) {
      throw new PostgresStoreException("clear memory", e);
    }
  }
}
