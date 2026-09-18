package io.pipelogiq.sdk.redis;

import static org.junit.jupiter.api.Assertions.*;

import io.pipelogiq.sdk.agent.model.*;
import java.net.URI;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.*;
import redis.clients.jedis.RedisClient;

class RedisStoreLiveTest {
  RedisClient client;
  URI uri;
  String prefix;

  @BeforeEach
  void connect() {
    String value = System.getenv("PIPELOGIQ_JAVA_REDIS_URL");
    Assumptions.assumeTrue(value != null && !value.isBlank(), "Live Redis is not configured");
    uri = URI.create(value);
    client = RedisClient.create(uri);
    prefix = "java-test-" + UUID.randomUUID();
    assertEquals("PONG", client.ping());
  }

  @AfterEach
  void clean() {
    if (client != null) {
      for (String key : client.keys(prefix + ":*")) client.del(key);
      client.close();
    }
  }

  @Test
  void sessionsPersistAcrossClientsUseNetJsonAndDoNotRefreshTtl() {
    var store = new RedisAgentSessionStore(client, Duration.ofMinutes(5), prefix);
    var history =
        List.of(
            new ConversationTurn("user", null, "hello", null),
            new ConversationTurn("approval", null, null, false));
    store.save("shared", history);
    String key = prefix + ":session:shared";
    assertTrue(client.get(key).contains("\"Approved\":false"));
    client.pexpire(key, 20_000);
    long before = client.pttl(key);
    try (var reopened = new RedisAgentSessionStore(uri, Duration.ofHours(2), prefix)) {
      assertEquals(history, reopened.load("shared"));
    }
    assertTrue(client.pttl(key) <= before);
    assertTrue(client.pttl(key) > 0);
    store.close();
    assertEquals("PONG", client.ping());
    store.clear("shared");
    assertNull(store.load("shared"));
  }

  @Test
  void sessionReadsDotNetFixtureAndActuallyExpires() throws Exception {
    String key = prefix + ":session:fixture";
    client.psetex(
        key,
        100,
        "[{\"Type\":\"assistant\",\"ToolName\":null,\"Content\":\"from .NET\",\"Approved\":null}]");
    var store = new RedisAgentSessionStore(client, Duration.ofSeconds(1), prefix);
    assertEquals("from .NET", store.load("fixture").get(0).content());
    long deadline = System.nanoTime() + Duration.ofSeconds(2).toNanos();
    while (client.exists(key) && System.nanoTime() < deadline) Thread.sleep(10);
    assertNull(store.load("fixture"));
  }

  @Test
  void memoryScoresDuplicatesExpiryAndNamespaces() {
    var store = new RedisAgentMemoryStore(client, Duration.ofMinutes(5), prefix);
    var early =
        new MemoryEntry("same", "s", "fact", "blue ship", Instant.parse("2026-01-01T00:00:00Z"), 0);
    var late =
        new MemoryEntry("late", "s", "fact", "blue", Instant.parse("2026-02-01T00:00:00Z"), 0);
    store.store(early);
    store.store(late);
    store.store(early);
    assertEquals(3, store.recall("s", "blue ship", 10).size());
    assertEquals("same", store.recall("s", "blue ship", 1).get(0).id());
    assertEquals("late", store.recall("s", "", 1).get(0).id());
    assertTrue(client.pttl(prefix + ":memory:s") > 0);
    client.pexpire(prefix + ":memory:s", 10_000);
    store.store(late);
    assertTrue(client.pttl(prefix + ":memory:s") > 200_000);
    try (var second = new RedisAgentMemoryStore(uri, null, prefix)) {
      assertEquals(4, second.recall("s", "blue", 10).size());
    }
    assertTrue(
        new RedisAgentMemoryStore(client, null, prefix + "other").recall("s", "blue", 5).isEmpty());
    assertTrue(store.recall("s", "blue", 0).isEmpty());
    assertThrows(IllegalArgumentException.class, () -> store.recall("s", "blue", -1));
    store.clearSession("s");
    assertTrue(store.recall("s", "blue", 5).isEmpty());
  }

  @Test
  void memoryDefaultHasNoTtlAndReadsNetFixture() {
    String key = prefix + ":memory:s";
    client.rpush(
        key,
        "{\"Id\":\"net\",\"SessionId\":\"s\",\"Category\":\"fact\",\"Content\":\"ships\",\"StoredAt\":\"2026-09-16T00:00:00.1234567+00:00\",\"RelevanceScore\":0}");
    var store = new RedisAgentMemoryStore(client, null, prefix);
    store.store(new MemoryEntry("s", "fact", "new ship"));
    assertEquals(-1, client.pttl(key));
    assertEquals(2, store.recall("s", "ships", 10).size());
    assertEquals("net", store.recall("s", "ships", 1).get(0).id());
  }
}
