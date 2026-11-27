# Pipelogiq Java SDK

Build durable pipelines, workers, schedules and agents on Java 17+. Current source version: **0.5.1**. Maven coordinates use `com.pipelogiq`; Java packages use `io.pipelogiq.sdk`.

## Start here

Install from this checkout with JDK 17 or 21 and `./mvnw install`. This installs into your local Maven repository; it does not publish to Maven Central. See [getting started](docs/getting-started.md) for the complete project, server requirements and first run.

```xml
<dependency>
  <groupId>com.pipelogiq</groupId>
  <artifactId>pipelogiq-sdk</artifactId>
  <version>0.5.1</version>
</dependency>
```

Place the connection settings in `pipelogiq.yml`:

```yaml
pipelogiq:
  api-url: ${PIPELOGIQ_API_URL:http://localhost:8081}
  api-key: ${PIPELOGIQ_API_KEY}
  worker-name: orders-java
  environment: development
  transport: http
```

Register your stage classes and run the worker:

```java
package example;

import io.pipelogiq.sdk.Pipelogiq;

public final class OrdersApp {
  public static void main(String[] args) {
    Pipelogiq.worker()
        .config("pipelogiq.yml")
        .stages(ValidateOrder.class, RecordOrder.class)
        .run();
  }
}
```

The [complete order example](docs/getting-started.md) supplies both stage classes, their input record and a producer. The SDK loads configuration, selects HTTP or AMQP, creates handlers, waits for readiness and handles shutdown. The server owns durable scheduling, retries and pipeline state. Your handlers implement business logic and make external side effects idempotent.

A separate producer shares one client across submissions:

```java
import io.pipelogiq.sdk.Pipelogiq;
import java.math.BigDecimal;

// Inside a producer method; Order and the stages are defined in the getting-started guide.
try (var client = Pipelogiq.connect("pipelogiq.yml")) {
  var created = client.pipeline("Process order")
      .idempotencyKey("order-123")
      .stage(ValidateOrder.class, new Order("123", new BigDecimal("42.50")))
      .stage(RecordOrder.class)
      .send();
  System.out.println(created.id());
}
```

Pipeline drafts reuse the client and do not need closing. Independent producers can use `StageRef<T>` contracts without depending on worker classes. Spring Boot is optional; its starter discovers stage beans and manages their lifecycle.

## Documentation

The [documentation index](docs/index.md) provides a learning path and task recipes.

- [Getting started](docs/getting-started.md): dependency, complete stages, worker, producer and expected results.
- [Configuration](docs/configuration.md): every YAML/environment setting and Spring differences.
- [Pipelines and typed operations](docs/workflows.md): context, retries, idempotency, approvals, events and logs.
- [Workers and dependency injection](docs/workers.md), [Spring Boot](docs/spring-boot.md), [schedules](docs/schedules.md).
- [Agents, stores, Telegram and OpenTelemetry](docs/advanced-runtime.md), [agent reference](sdk-agent/README.md).
- [Testing](docs/testing.md), [migration](docs/migration.md), [troubleshooting](docs/troubleshooting.md).
- [Compilable examples](examples/README.md), [Java/.NET differences](docs/java-dotnet-differences.md), [feature parity](docs/parity.md).

## Choose modules

Use the first row for an ordinary application. Add optional integrations only when needed.

| Artifact under `com.pipelogiq`, version `0.5.1` | Purpose |
| --- | --- |
| [pipelogiq-sdk](sdk-runtime/README.md) | Recommended facade: YAML/env configuration, worker lifecycle, typed client, HTTP and AMQP |
| [pipelogiq-sdk-spring-boot-starter](sdk-spring-boot-starter/README.md) | Spring Boot 3 client beans, stage discovery and invocation scopes |
| [pipelogiq-sdk-core](sdk-core/README.md) | Typed and low-level clients, builders, execution contracts |
| [pipelogiq-sdk-http](sdk-http/README.md) | HTTP transport for applications assembling the lower-level modules |
| [pipelogiq-sdk-amqp](sdk-amqp/README.md) | RabbitMQ transport for applications assembling the lower-level modules |
| [pipelogiq-sdk-agent](sdk-agent/README.md) | Agent runtime, model routing, tools, approvals and Telegram |
| [pipelogiq-sdk-redis](sdk-redis/README.md) | Shared Redis session and memory stores |
| [pipelogiq-sdk-postgres](sdk-postgres/README.md) | Shared PostgreSQL session and memory stores |
| [pipelogiq-sdk-observability](sdk-observability/README.md) | Optional OpenTelemetry bridge and agent metric instruments |
| [pipelogiq-sdk-testing](sdk-testing/README.md) | Deterministic agent tests using production handlers |

## Verification and releases

Run Maven commands sequentially in a checkout. Start with `./mvnw clean verify`; infrastructure tests require explicit Lab configuration. [Testing](docs/testing.md) explains the different layers and their limits. The [September 22 verification report](docs/ergonomics-verification.md) records executed checks; [earlier release evidence](docs/release-0.5.0.md) is retained separately. A skipped integration test is not a successful integration run.

Local builds do not imply registry availability. [Release preparation](docs/releasing.md) and [Maven Central setup](docs/maven-central-setup.ru.md) cover publication. [Repository hygiene](docs/source-hygiene.md) covers generated artifacts and credentials.
