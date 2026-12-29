# Redis agent stores (`com.pipelogiq:pipelogiq-sdk-redis`)

Artifact: **`com.pipelogiq:pipelogiq-sdk-redis:0.5.1`** on [Maven Central](https://central.sonatype.com/artifact/com.pipelogiq/pipelogiq-sdk-redis). Supplies `RedisAgentSessionStore`, `RedisAgentMemoryStore` and the recommended `RedisAgentStores` pair. Optional (uses Jedis; no Redis connection is created by adding the dependency alone). Licensed under the [MIT License](../LICENSE).

```xml
<dependency>
  <groupId>com.pipelogiq</groupId>
  <artifactId>pipelogiq-sdk-redis</artifactId>
  <version>0.5.1</version>
</dependency>
```

Use Redis when multiple agent workers or restarted workers must share history/memory. The [store integration recipe](../docs/advanced-runtime.md#shared-redis-and-postgresql-stores) shows builder attachment and lifecycle.

```java
import io.pipelogiq.sdk.redis.RedisAgentStores;
import java.net.URI;
import java.time.Duration;

// At application startup, before building/starting the agent worker.
try (var stores = RedisAgentStores.connect(
    URI.create(System.getenv("REDIS_URL")), Duration.ofHours(2), null, "orders")) {
  stores.attachTo(agent); // agent is your configured AgentRuntime.
  // Start and await the worker here, then stop it before stores close.
}
```

`connect` creates and owns one shared pool. `using(existingRedisClient)` borrows a client and leaves it open when the pair closes. Configure connection/pool timeouts on the supplied client for application-specific tuning. `stores.sessions()` and `stores.memory()` expose individual interfaces; `AgentRuntime.builder().stores(stores)` attaches both at construction.

| Setting/behavior | Contract |
| --- | --- |
| Default prefix | `pipelogiq`; choose a shared prefix only when data should be shared |
| Session TTL | Two hours; save refreshes TTL, load does not |
| Memory TTL | None by default; optional TTL refreshes on append, not read |
| Session save | Replaces the whole history; concurrent writes are last-writer-wins |
| Memory append | Preserves duplicate IDs, matching the Redis .NET implementation |
| Recall | Word-based ranking, not vector search |

Serialize simultaneous conversations for the same session when merging is required. Closing an owned client before the worker stops can fail in-flight store calls. Credentials belong in application configuration, not committed URI literals.

Persisted formats and key names interoperate with .NET; see the [exact store contract](../docs/parity.md#persistent-stores-exact-compatibility-contract) and [cross-language verification](../docs/testing.md#live-lab-and-cross-language-checks). Synchronous Java store calls do not accept .NET cancellation tokens.
