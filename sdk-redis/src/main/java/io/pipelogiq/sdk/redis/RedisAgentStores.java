package io.pipelogiq.sdk.redis;

import io.pipelogiq.sdk.agent.store.AgentStores;
import java.net.URI;
import java.time.Duration;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;
import redis.clients.jedis.RedisClient;

/** Both stores share one pool. URI factories own it; supplied clients remain caller-owned. */
public final class RedisAgentStores implements AgentStores {
  private final RedisClient client;
  private final boolean ownsClient;
  private final RedisAgentSessionStore sessions;
  private final RedisAgentMemoryStore memory;
  private final AtomicBoolean closed = new AtomicBoolean();

  private RedisAgentStores(
      RedisClient client,
      boolean ownsClient,
      Duration sessionTtl,
      Duration memoryTtl,
      String prefix) {
    this.client = Objects.requireNonNull(client);
    this.ownsClient = ownsClient;
    sessions = new RedisAgentSessionStore(client, sessionTtl, prefix);
    memory = new RedisAgentMemoryStore(client, memoryTtl, prefix);
  }

  public static RedisAgentStores connect(URI uri) {
    return connect(uri, Duration.ofHours(2), null, "pipelogiq");
  }

  public static RedisAgentStores connect(
      URI uri, Duration sessionTtl, Duration memoryTtl, String prefix) {
    RedisStoreCodec.millis(sessionTtl);
    if (memoryTtl != null) RedisStoreCodec.millis(memoryTtl);
    RedisStoreCodec.prefix(prefix);
    var client = RedisClient.create(uri);
    try {
      return new RedisAgentStores(client, true, sessionTtl, memoryTtl, prefix);
    } catch (RuntimeException | Error error) {
      client.close();
      throw error;
    }
  }

  public static RedisAgentStores using(RedisClient client) {
    return using(client, Duration.ofHours(2), null, "pipelogiq");
  }

  public static RedisAgentStores using(
      RedisClient client, Duration sessionTtl, Duration memoryTtl, String prefix) {
    return new RedisAgentStores(client, false, sessionTtl, memoryTtl, prefix);
  }

  public RedisAgentSessionStore sessions() {
    return sessions;
  }

  public RedisAgentMemoryStore memory() {
    return memory;
  }

  public void close() {
    if (closed.compareAndSet(false, true) && ownsClient) client.close();
  }
}
