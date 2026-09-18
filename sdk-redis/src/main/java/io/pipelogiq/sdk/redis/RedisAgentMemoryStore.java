package io.pipelogiq.sdk.redis;

import io.pipelogiq.sdk.agent.model.MemoryEntry;
import io.pipelogiq.sdk.agent.store.AgentMemoryStore;
import java.net.URI;
import java.time.Duration;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import redis.clients.jedis.RedisClient;

/** Append-only memory lists with optional expiration refreshed by writes, never reads. */
public final class RedisAgentMemoryStore implements AgentMemoryStore {
  private final RedisClient redis;
  private final Long ttlMillis;
  private final String keyPrefix;
  private final boolean ownsClient;

  public RedisAgentMemoryStore(RedisClient redis) {
    this(redis, null, "pipelogiq");
  }

  public RedisAgentMemoryStore(RedisClient redis, Duration entryTtl, String keyPrefix) {
    this(redis, entryTtl, keyPrefix, false);
  }

  public RedisAgentMemoryStore(URI redisUri) {
    this(redisUri, null, "pipelogiq");
  }

  public RedisAgentMemoryStore(URI redisUri, Duration entryTtl, String keyPrefix) {
    this(create(redisUri, entryTtl, keyPrefix), entryTtl, keyPrefix, true);
  }

  private RedisAgentMemoryStore(
      RedisClient redis, Duration ttl, String prefix, boolean ownsClient) {
    this.ttlMillis = ttl == null ? null : RedisStoreCodec.millis(ttl);
    this.keyPrefix = RedisStoreCodec.prefix(prefix);
    this.redis = Objects.requireNonNull(redis, "redis");
    this.ownsClient = ownsClient;
  }

  private static RedisClient create(URI uri, Duration ttl, String prefix) {
    if (ttl != null) RedisStoreCodec.millis(ttl);
    RedisStoreCodec.prefix(prefix);
    return RedisClient.create(uri);
  }

  private String key(String id) {
    return keyPrefix + ":memory:" + Objects.requireNonNull(id, "sessionId");
  }

  @Override
  public void store(MemoryEntry entry) {
    Objects.requireNonNull(entry, "entry");
    String key = key(entry.sessionId());
    String json = RedisStoreCodec.memory(entry);
    if (ttlMillis == null) redis.rpush(key, json);
    else
      redis.eval(
          "redis.call('RPUSH',KEYS[1],ARGV[1]); return redis.call('PEXPIRE',KEYS[1],ARGV[2])",
          List.of(key),
          List.of(json, ttlMillis.toString()));
  }

  @Override
  public List<MemoryEntry> recall(String sessionId, String query, int maxEntries) {
    if (maxEntries < 0) throw new IllegalArgumentException("maxEntries must not be negative");
    if (maxEntries == 0) return List.of();
    Objects.requireNonNull(query, "query");
    return redis.lrange(key(sessionId), 0, -1).stream()
        .map(RedisStoreCodec::memory)
        .filter(Objects::nonNull)
        .map(entry -> entry.withScore(RedisStoreCodec.score(entry.content(), query)))
        .sorted(
            Comparator.comparing(MemoryEntry::relevanceScore)
                .reversed()
                .thenComparing(MemoryEntry::storedAt, Comparator.reverseOrder()))
        .limit(maxEntries)
        .toList();
  }

  @Override
  public void clearSession(String sessionId) {
    redis.del(key(sessionId));
  }

  @Override
  public void close() {
    if (ownsClient) redis.close();
  }
}
