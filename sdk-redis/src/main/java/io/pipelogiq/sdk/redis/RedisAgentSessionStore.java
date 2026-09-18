package io.pipelogiq.sdk.redis;

import io.pipelogiq.sdk.agent.model.ConversationTurn;
import io.pipelogiq.sdk.agent.store.AgentSessionStore;
import java.net.URI;
import java.time.Duration;
import java.util.List;
import java.util.Objects;
import redis.clients.jedis.RedisClient;

/** Shared .NET/Java session storage. Reads do not extend the expiration time. */
public final class RedisAgentSessionStore implements AgentSessionStore {
  private final RedisClient redis;
  private final long ttlMillis;
  private final String keyPrefix;
  private final boolean ownsClient;

  /** The supplied thread-safe Redis client remains owned by its caller. */
  public RedisAgentSessionStore(RedisClient redis) {
    this(redis, Duration.ofHours(2), "pipelogiq");
  }

  public RedisAgentSessionStore(RedisClient redis, Duration sessionTtl, String keyPrefix) {
    this(redis, sessionTtl, keyPrefix, false);
  }

  /** This store owns the connection pool created from the URI; close the store when finished. */
  public RedisAgentSessionStore(URI redisUri, Duration sessionTtl, String keyPrefix) {
    this(create(redisUri, sessionTtl, keyPrefix), sessionTtl, keyPrefix, true);
  }

  public RedisAgentSessionStore(URI redisUri) {
    this(redisUri, Duration.ofHours(2), "pipelogiq");
  }

  private RedisAgentSessionStore(
      RedisClient redis, Duration ttl, String prefix, boolean ownsClient) {
    this.ttlMillis = RedisStoreCodec.millis(ttl);
    this.keyPrefix = RedisStoreCodec.prefix(prefix);
    this.redis = Objects.requireNonNull(redis, "redis");
    this.ownsClient = ownsClient;
  }

  private static RedisClient create(URI uri, Duration ttl, String prefix) {
    RedisStoreCodec.millis(ttl);
    RedisStoreCodec.prefix(prefix);
    return RedisClient.create(uri);
  }

  private String key(String id) {
    return keyPrefix + ":session:" + Objects.requireNonNull(id, "sessionId");
  }

  @Override
  public List<ConversationTurn> load(String sessionId) {
    String value = redis.get(key(sessionId));
    return value == null || value.isEmpty() ? null : RedisStoreCodec.history(value);
  }

  @Override
  public void save(String sessionId, List<ConversationTurn> history) {
    redis.psetex(
        key(sessionId),
        ttlMillis,
        RedisStoreCodec.history(Objects.requireNonNull(history, "history")));
  }

  @Override
  public void clear(String sessionId) {
    redis.del(key(sessionId));
  }

  @Override
  public void close() {
    if (ownsClient) redis.close();
  }
}
