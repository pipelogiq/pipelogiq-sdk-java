package io.pipelogiq.sdk.integration;

import static org.junit.jupiter.api.Assertions.*;

import io.pipelogiq.sdk.agent.model.*;
import io.pipelogiq.sdk.agent.store.*;
import io.pipelogiq.sdk.postgres.*;
import io.pipelogiq.sdk.redis.*;
import java.net.URI;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.*;

/** Run by scripts/cross-language-stores.py between real .NET write and verify processes. */
class CrossLanguageStoresTest {
  private String prefix() {
    String value = System.getenv("PIPELOGIQ_CROSS_LANGUAGE_PREFIX");
    Assumptions.assumeTrue(
        value != null,
        "Run scripts/cross-language-stores.py to execute real bidirectional interoperability");
    assertTrue(value.startsWith("java-net-interop-"));
    return value;
  }

  @Test
  void redisReadsDotNetAndWritesJavaForDotNet() {
    String prefix = prefix();
    URI uri = URI.create(required("PIPELOGIQ_JAVA_REDIS_URL"));
    try (var sessions = new RedisAgentSessionStore(uri, Duration.ofMinutes(10), prefix);
        var memory = new RedisAgentMemoryStore(uri, Duration.ofMinutes(10), prefix)) {
      exchange(sessions, memory);
    }
  }

  @Test
  void postgresReadsDotNetAndWritesJavaForDotNet() {
    String prefix = prefix();
    String url = required("PIPELOGIQ_JAVA_POSTGRES_URL"),
        user = required("PIPELOGIQ_JAVA_POSTGRES_USER"),
        password = required("PIPELOGIQ_JAVA_POSTGRES_PASSWORD");
    var sessions =
        new PostgresAgentSessionStore(url, user, password, Duration.ofMinutes(10), prefix);
    var memory = new PostgresAgentMemoryStore(url, user, password, prefix);
    exchange(sessions, memory);
  }

  private void exchange(AgentSessionStore sessions, AgentMemoryStore memory) {
    var history = sessions.load("net");
    assertNotNull(history);
    assertEquals(2, history.size());
    assertEquals("user", history.get(0).type());
    assertEquals("from .NET: судно 🚢", history.get(0).content());
    assertNull(history.get(0).approved());
    assertEquals(false, history.get(1).approved());
    assertEquals("reserve", history.get(1).toolName());
    var entries = memory.recall("net", "blue ship", 5);
    assertEquals(1, entries.size());
    assertEquals("net-entry", entries.get(0).id());
    assertEquals("net", entries.get(0).sessionId());
    assertEquals("fact", entries.get(0).category());
    assertEquals("blue .NET ship 🚢", entries.get(0).content());
    assertEquals(1f, entries.get(0).relevanceScore());
    assertEquals(2026, entries.get(0).storedAt().atOffset(ZoneOffset.UTC).getYear());
    sessions.save(
        "java",
        List.of(
            new ConversationTurn("assistant", null, "from Java: судно 🚢", null),
            new ConversationTurn("approval", "reserve", null, true)));
    memory.store(
        new MemoryEntry(
            "java-entry",
            "java",
            "fact",
            "blue Java ship 🚢",
            Instant.parse("2026-09-16T12:30:00.123456Z"),
            0));
  }

  private static String required(String name) {
    return Objects.requireNonNull(System.getenv(name), "Missing " + name);
  }
}
