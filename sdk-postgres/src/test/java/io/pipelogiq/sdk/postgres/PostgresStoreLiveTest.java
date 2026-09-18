package io.pipelogiq.sdk.postgres;

import static org.junit.jupiter.api.Assertions.*;

import io.pipelogiq.sdk.agent.model.*;
import java.sql.*;
import java.time.*;
import java.util.*;
import javax.sql.DataSource;
import org.junit.jupiter.api.*;

class PostgresStoreLiveTest {
  DataSource source;
  String prefix;

  @BeforeEach
  void connect() {
    String url = System.getenv("PIPELOGIQ_JAVA_POSTGRES_URL");
    Assumptions.assumeTrue(url != null && !url.isBlank(), "Live PostgreSQL is not configured");
    source =
        PostgresStoreSupport.dataSource(
            url,
            System.getenv("PIPELOGIQ_JAVA_POSTGRES_USER"),
            System.getenv("PIPELOGIQ_JAVA_POSTGRES_PASSWORD"));
    prefix = "java-" + UUID.randomUUID();
    new PostgresAgentSessionStore(source).ensureSchema();
    new PostgresAgentMemoryStore(source).ensureSchema();
  }

  @AfterEach
  void cleanup() throws Exception {
    if (source != null)
      try (var c = source.getConnection()) {
        for (String table : List.of("pipelogiq_sessions", "pipelogiq_memory"))
          try (var s =
              c.prepareStatement("DELETE FROM " + table + " WHERE starts_with(session_id,?)")) {
            s.setString(1, PostgresStoreSupport.namespace(prefix));
            s.executeUpdate();
          }
      }
  }

  @Test
  void sessionReadsNetFixtureAndSurvivesNewStore() throws Exception {
    String id = PostgresStoreSupport.namespace(prefix) + "s";
    try (var c = source.getConnection();
        var q =
            c.prepareStatement(
                "INSERT INTO pipelogiq_sessions(session_id,history,expires_at)"
                    + " VALUES(?,?::jsonb,now()+interval '1 hour')")) {
      q.setString(1, id);
      q.setString(
          2, "[{\"Type\":\"user\",\"ToolName\":null,\"Content\":\"from .NET\",\"Approved\":null}]");
      q.executeUpdate();
    }
    var store = new PostgresAgentSessionStore(source, Duration.ofMinutes(5), prefix);
    assertEquals("from .NET", store.load("s").get(0).content());
    var history = List.of(new ConversationTurn("assistant", null, "from Java", true));
    store.save("s", history);
    store.close();
    assertEquals(
        history, new PostgresAgentSessionStore(source, Duration.ofMinutes(5), prefix).load("s"));
    try (var c = source.getConnection();
        var q =
            c.prepareStatement(
                "SELECT history->0->>'Type',expires_at FROM pipelogiq_sessions WHERE"
                    + " session_id=?")) {
      q.setString(1, id);
      try (var rows = q.executeQuery()) {
        assertTrue(rows.next());
        assertEquals("assistant", rows.getString(1));
        assertTrue(
            rows.getObject(2, OffsetDateTime.class)
                .toInstant()
                .isAfter(Instant.now().plusSeconds(200)));
      }
    }
    store.clear("s");
    assertNull(store.load("s"));
  }

  @Test
  void expirationDoesNotRefreshAndCleanupIsNamespaceScoped() throws Exception {
    var store = new PostgresAgentSessionStore(source, Duration.ofMinutes(5), prefix);
    store.save("expired", List.of());
    store.save("live", List.of());
    String foreign = prefix + "-foreign";
    var other = new PostgresAgentSessionStore(source, Duration.ofMinutes(5), foreign);
    other.save("expired", List.of());
    try {
      try (var c = source.getConnection();
          var q =
              c.prepareStatement(
                  "UPDATE pipelogiq_sessions SET expires_at=now()-interval '1 second' WHERE"
                      + " session_id IN (?,?)")) {
        q.setString(1, PostgresStoreSupport.namespace(prefix) + "expired");
        q.setString(2, PostgresStoreSupport.namespace(foreign) + "expired");
        assertEquals(2, q.executeUpdate());
      }
      assertNull(store.load("expired"));
      assertEquals(List.of(), store.load("live"));
      assertEquals(1, store.deleteExpired());
      assertEquals(1, other.deleteExpired());
    } finally {
      other.clear("expired");
    }
  }

  @Test
  void memoryIsRankedDeduplicatedPersistentAndNamespaced() {
    var store = new PostgresAgentMemoryStore(source, prefix);
    var old =
        new MemoryEntry("same", "s", "fact", "blue ship", Instant.parse("2026-01-01T00:00:00Z"), 0);
    var fresh =
        new MemoryEntry("fresh", "s", "fact", "blue", Instant.parse("2026-02-01T00:00:00Z"), 0);
    store.store(old);
    store.store(fresh);
    store.store(new MemoryEntry("same", "s", "fact", "SHOULD NOT REPLACE", Instant.now(), 0));
    var reopened = new PostgresAgentMemoryStore(source, prefix);
    assertEquals(2, reopened.recall("s", "blue", 10).size());
    assertEquals("same", reopened.recall("s", "blue ship", 1).get(0).id());
    assertEquals("fresh", reopened.recall("s", "", 1).get(0).id());
    assertTrue(
        new PostgresAgentMemoryStore(source, prefix + "other").recall("s", "blue", 10).isEmpty());
    assertTrue(store.recall("s", "blue", 0).isEmpty());
    assertThrows(IllegalArgumentException.class, () -> store.recall("s", "blue", -1));
    store.clearSession("s");
    assertTrue(store.recall("s", "blue", 5).isEmpty());
  }

  @Test
  void schemaInitializationIsIdempotent() {
    var session = new PostgresAgentSessionStore(source);
    session.ensureSchema();
    session.ensureSchema();
    var memory = new PostgresAgentMemoryStore(source);
    memory.ensureSchema();
    memory.ensureSchema();
  }
}
