# Configuration reference

The standalone `pipelogiq-sdk` facade loads `PipelogiqConfig`; the Spring starter uses Spring property binding. Both produce the same runtime configuration, but they do not use identical environment-source precedence.

## Standalone YAML and environment

`Pipelogiq.worker().config("pipelogiq.yml")` and `Pipelogiq.connect("pipelogiq.yml")` use the same loader. A filesystem path or `classpath:pipelogiq.yml` is accepted. Without `.config(...)`, the worker builder loads environment variables. Configuration is read once, not reloaded while the worker runs.

```yaml
pipelogiq:
  api-url: ${PIPELOGIQ_API_URL:http://localhost:8081}
  api-key: ${PIPELOGIQ_API_KEY}
  worker-name: orders-java
  environment: development
  transport: http
  max-concurrency: 4
  api-timeout: 30s
  startup-timeout: 30s
  drain-grace-period: 30s
  heartbeat-interval: 5s
  lease-renew-interval: 5s
```

Precedence is **defaults → YAML → explicit `PIPELOGIQ_*` environment overrides**. Placeholders `${NAME}` require a value; `${NAME:default}` supplies a fallback. Environment overrides are applied after file values. The standalone file accepts a single `pipelogiq` mapping and rejects unknown keys, duplicate keys, invalid values and unresolved placeholders before a network connection is attempted.

| YAML key under `pipelogiq` | Standalone environment variable | Default / meaning |
| --- | --- | --- |
| `api-url` | `PIPELOGIQ_API_URL` | `http://localhost:8081`; absolute HTTP(S) URL |
| `api-key` | `PIPELOGIQ_API_KEY` | Required application API key |
| `worker-name` | `PIPELOGIQ_WORKER_NAME` | `java-worker`; diagnostic identity |
| `environment` | `PIPELOGIQ_ENVIRONMENT` | `prod`; worker environment metadata |
| `transport` | `PIPELOGIQ_TRANSPORT` | `http`; accepts `http` or `amqp` |
| `max-concurrency` | `PIPELOGIQ_MAX_CONCURRENCY` | `4`; positive active execution limit |
| `api-timeout` | `PIPELOGIQ_API_TIMEOUT` | `30s`; API request timeout |
| `startup-timeout` | `PIPELOGIQ_STARTUP_TIMEOUT` | `30s`; worker readiness bound |
| `drain-grace-period` | `PIPELOGIQ_DRAIN_GRACE_PERIOD` | `30s`; graceful shutdown bound, zero allowed |
| `heartbeat-interval` | `PIPELOGIQ_HEARTBEAT_INTERVAL` | `5s`; heartbeat cadence |
| `lease-renew-interval` | `PIPELOGIQ_LEASE_RENEW_INTERVAL` | `5s`; execution lease renewal cadence |
| `amqp.url` | `PIPELOGIQ_RABBITMQ_URL` | Absent: use the broker address from authenticated server bootstrap |

Duration values accept `250ms`, `30s`, `2m`, `1h` and ISO-8601 such as `PT30S`. All duration settings other than the drain grace period must be positive. Stage/schedule duration APIs have additional whole-second requirements; they are separate from connection settings.

Change `transport: amqp` to select RabbitMQ. The server normally supplies its address and topology. Only override the broker URL for a network layout where the bootstrap address is unreachable from this worker:

```yaml
pipelogiq:
  api-key: ${PIPELOGIQ_API_KEY}
  transport: amqp
  amqp:
    url: ${PIPELOGIQ_RABBITMQ_URL}
```

There is no silent transport fallback. AMQP still needs the HTTP API for bootstrap, heartbeats and leases. Application identity comes from authenticated bootstrap; there is no manually configured `app-id`.

## Spring Boot differences

Place the settings under `pipelogiq` in `application.yml`. Spring supplies property-source precedence, profiles, command-line arguments and relaxed binding. The starter does **not** run the standalone environment-override pass again. To reuse the exact standalone environment names, use explicit placeholders:

```yaml
pipelogiq:
  api-url: ${PIPELOGIQ_API_URL:http://localhost:8081}
  api-key: ${PIPELOGIQ_API_KEY}
  worker-name: ${PIPELOGIQ_WORKER_NAME:orders-spring}
  environment: ${PIPELOGIQ_ENVIRONMENT:development}
  transport: ${PIPELOGIQ_TRANSPORT:http}
  max-concurrency: ${PIPELOGIQ_MAX_CONCURRENCY:4}
  auto-startup: true
```

For a Spring broker override, add `pipelogiq.amqp.url: ${PIPELOGIQ_RABBITMQ_URL}` only when that variable is set. `PIPELOGIQ_RABBITMQ_URL` is a standalone alias; do not assume Spring maps it to the nested `amqp.url` property automatically.

For a standalone non-web Spring worker, also set `spring.main.keep-alive: true`; that is a Spring Boot setting outside the `pipelogiq` mapping. Without a server or another non-daemon lifetime owner, the JVM can exit immediately after bootstrap. See the complete [Spring configuration](spring-boot.md#configure-and-register-stage-beans).

`auto-startup` defaults to `true` and is **Spring-only**. Setting it to `false` leaves startup under application control; it does not disable creation of the client or lifecycle bean. The standalone loader rejects this property. See [Spring Boot](spring-boot.md) for bean discovery and scopes.

## Programmatic configuration and ownership

Reuse a loaded configuration when creating more than one component:

```java
import io.pipelogiq.sdk.Pipelogiq;
import io.pipelogiq.sdk.PipelogiqConfig;

// At application startup; stage classes come from the getting-started example.
var config = PipelogiqConfig.load("pipelogiq.yml");
try (var worker = Pipelogiq.worker().config(config)
    .stages(ValidateOrder.class, RecordOrder.class).start()) {
  var created = worker.client().pipeline("Order")
      .stage(ValidateOrder.class, order).stage(RecordOrder.class).send();
  // Keep the application alive while work is needed. Do not close immediately in a real service.
}
```

Here `order` is an `Order` value supplied by the calling method. The handle owns its internally created client. Its client must not outlive the handle.

Advanced integrations can construct `PipelogiqOptions` and `PipelogiqConfig` directly. Options such as worker instance/version metadata, capabilities, client-owned AMQP topology and a custom HTTP client are programmatic integrations, not extra YAML keys. Unknown YAML keys do not become arbitrary option overrides.

Keep one configuration/client per application identity. There is no process-global API-key fallback. A provided `PipelogiqApiClient` remains caller-owned; the worker closes only clients it creates. Configure private TLS trust and proxies on a Java `HttpClient` and inject it through the low-level client. There is no SDK trust-all certificate switch.
