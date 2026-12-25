# PostgreSQL agent stores (`com.pipelogiq:pipelogiq-sdk-postgres`)

Artifact: **`com.pipelogiq:pipelogiq-sdk-postgres:0.5.1`** on [Maven Central](https://central.sonatype.com/artifact/com.pipelogiq/pipelogiq-sdk-postgres). Supplies `PostgresAgentSessionStore`, `PostgresAgentMemoryStore` and the recommended `PostgresAgentStores` pair through JDBC/pgJDBC. Licensed under the [MIT License](../LICENSE).

```xml
<dependency>
  <groupId>com.pipelogiq</groupId>
  <artifactId>pipelogiq-sdk-postgres</artifactId>
  <version>0.5.1</version>
</dependency>
```

Use PostgreSQL for agent history/memory shared across workers and restarts. Schema creation is explicit:

```java
import io.pipelogiq.sdk.postgres.PostgresAgentStores;

// At startup: dataSource is your application-owned javax.sql.DataSource;
// agent is your configured AgentRuntime.
try (var stores = new PostgresAgentStores(dataSource)) {
  stores.ensureSchema();
  stores.attachTo(agent);
  // Start and await the worker here, then stop it before leaving this block.
}
```

Applications with managed migrations may provision the equivalent schema instead of calling `ensureSchema`. The method creates both existing .NET-compatible store schemas idempotently; it is not a general schema migration framework. A JDBC URL/user/password constructor is available for simple applications. For production pool and timeout control, supply a configured `DataSource`.

The pair and stores never close a supplied `DataSource`; each operation closes its borrowed JDBC connection. Stop all dependent workers before closing the application's pool. `AgentRuntime.builder().stores(stores)` attaches both stores; `sessions()` and `memory()` remain available separately.

| Setting/behavior | Contract |
| --- | --- |
| Default session TTL | Two hours; save refreshes expiration, load does not |
| Namespace | None by default; optional prefix in `new PostgresAgentStores(dataSource, ttl, prefix)` |
| Session save | Whole-history upsert; concurrent writes are last-writer-wins |
| Expired cleanup | Explicit `sessions().deleteExpired()`; configured namespace limits deletion |
| Memory TTL | None |
| Duplicate memory ID | Ignored, matching the PostgreSQL .NET implementation |
| Recall | Word-based score on recent candidates, not vector search |

Serialize concurrent runs for one session if their histories must not overwrite each other. Use namespaces deliberately when multiple applications share tables. Java calls are synchronous; application executor/timeout policy remains outside the store interface.

See [complete integration/lifecycle](../docs/advanced-runtime.md#shared-redis-and-postgresql-stores), [exact interop contract](../docs/parity.md#persistent-stores-exact-compatibility-contract), and [cross-language testing](../docs/testing.md#live-lab-and-cross-language-checks).
