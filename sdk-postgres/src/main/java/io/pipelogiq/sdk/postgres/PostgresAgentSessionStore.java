package io.pipelogiq.sdk.postgres;

import io.pipelogiq.sdk.agent.model.ConversationTurn;
import io.pipelogiq.sdk.agent.store.AgentSessionStore;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Objects;
import javax.sql.DataSource;

/**
 * JDBC session storage compatible with Pipelogiq.Sdk.Postgres. Call ensureSchema once at startup.
 */
public final class PostgresAgentSessionStore implements AgentSessionStore {
  private static final String SCHEMA =
      """
      CREATE TABLE IF NOT EXISTS pipelogiq_sessions (
        session_id TEXT PRIMARY KEY, history JSONB NOT NULL,
        saved_at TIMESTAMPTZ NOT NULL DEFAULT now(), expires_at TIMESTAMPTZ NOT NULL);
      CREATE INDEX IF NOT EXISTS idx_pipelogiq_sessions_expires ON pipelogiq_sessions(expires_at);
      """;
  private final DataSource source;
  private final Duration ttl;
  private final String namespace;

  /** The caller owns the DataSource; each operation borrows and closes one connection. */
  public PostgresAgentSessionStore(DataSource source) {
    this(source, Duration.ofHours(2), null);
  }

  public PostgresAgentSessionStore(DataSource source, Duration sessionTtl, String keyPrefix) {
    this.source = Objects.requireNonNull(source, "source");
    this.ttl = PostgresStoreSupport.ttl(sessionTtl);
    this.namespace = PostgresStoreSupport.namespace(keyPrefix);
  }

  public PostgresAgentSessionStore(String jdbcUrl, String user, String password) {
    this(PostgresStoreSupport.dataSource(jdbcUrl, user, password));
  }

  public PostgresAgentSessionStore(
      String jdbcUrl, String user, String password, Duration sessionTtl, String keyPrefix) {
    this(PostgresStoreSupport.dataSource(jdbcUrl, user, password), sessionTtl, keyPrefix);
  }

  public PostgresAgentSessionStore(String jdbcUrl) {
    this(jdbcUrl, null, null);
  }

  private String key(String sessionId) {
    return namespace + Objects.requireNonNull(sessionId, "sessionId");
  }

  public void ensureSchema() {
    PostgresStoreSupport.schema(source, SCHEMA);
  }

  @Override
  public List<ConversationTurn> load(String sessionId) {
    try (Connection connection = source.getConnection();
        var command =
            connection.prepareStatement(
                "SELECT history::text FROM pipelogiq_sessions WHERE session_id=? AND"
                    + " expires_at>now()")) {
      command.setString(1, key(sessionId));
      try (var rows = command.executeQuery()) {
        return rows.next() ? PostgresStoreSupport.history(rows.getString(1)) : null;
      }
    } catch (SQLException e) {
      throw new PostgresStoreException("load a session", e);
    }
  }

  @Override
  public void save(String sessionId, List<ConversationTurn> history) {
    String json = PostgresStoreSupport.history(Objects.requireNonNull(history, "history"));
    try (Connection connection = source.getConnection();
        var command =
            connection.prepareStatement(
                "INSERT INTO pipelogiq_sessions(session_id,history,saved_at,expires_at)"
                    + " VALUES(?,?::jsonb,now(),?) ON CONFLICT(session_id) DO UPDATE SET"
                    + " history=EXCLUDED.history,saved_at=EXCLUDED.saved_at,expires_at=EXCLUDED.expires_at")) {
      command.setString(1, key(sessionId));
      command.setString(2, json);
      command.setObject(3, OffsetDateTime.ofInstant(Instant.now().plus(ttl), ZoneOffset.UTC));
      command.executeUpdate();
    } catch (SQLException e) {
      throw new PostgresStoreException("save a session", e);
    }
  }

  @Override
  public void clear(String sessionId) {
    try (Connection connection = source.getConnection();
        var command =
            connection.prepareStatement("DELETE FROM pipelogiq_sessions WHERE session_id=?")) {
      command.setString(1, key(sessionId));
      command.executeUpdate();
    } catch (SQLException e) {
      throw new PostgresStoreException("clear a session", e);
    }
  }

  /**
   * Deletes expired rows only in this prefix, or all expired rows when no prefix was configured.
   */
  public int deleteExpired() {
    try (Connection connection = source.getConnection();
        var command =
            connection.prepareStatement(
                "DELETE FROM pipelogiq_sessions WHERE expires_at<=now()"
                    + (namespace.isEmpty() ? "" : " AND starts_with(session_id,?)"))) {
      if (!namespace.isEmpty()) command.setString(1, namespace);
      return command.executeUpdate();
    } catch (SQLException e) {
      throw new PostgresStoreException("delete expired sessions", e);
    }
  }
}
