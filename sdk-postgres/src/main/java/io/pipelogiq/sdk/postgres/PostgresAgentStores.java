package io.pipelogiq.sdk.postgres;

import io.pipelogiq.sdk.agent.store.AgentStores;
import java.time.Duration;
import javax.sql.DataSource;

/** Both stores use the same caller-owned DataSource. Schema creation remains explicit. */
public final class PostgresAgentStores implements AgentStores {
  private final PostgresAgentSessionStore sessions;
  private final PostgresAgentMemoryStore memory;

  public PostgresAgentStores(DataSource source) {
    this(source, Duration.ofHours(2), null);
  }

  public PostgresAgentStores(DataSource source, Duration sessionTtl, String prefix) {
    sessions = new PostgresAgentSessionStore(source, sessionTtl, prefix);
    memory = new PostgresAgentMemoryStore(source, prefix);
  }

  public PostgresAgentStores(String jdbcUrl, String user, String password) {
    this(PostgresStoreSupport.dataSource(jdbcUrl, user, password));
  }

  public PostgresAgentSessionStore sessions() {
    return sessions;
  }

  public PostgresAgentMemoryStore memory() {
    return memory;
  }

  public void ensureSchema() {
    sessions.ensureSchema();
    memory.ensureSchema();
  }

  public void close() {
    /* The caller owns the DataSource. */
  }
}
