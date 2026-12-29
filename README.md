# Pipelogiq Java SDK

[![Maven Central](https://img.shields.io/badge/Maven_Central-0.5.1-blue)](https://central.sonatype.com/artifact/com.pipelogiq/pipelogiq-sdk)
[![License: MIT](https://img.shields.io/badge/License-MIT-green.svg)](LICENSE)

Java 17+ workflow clients, workers, Spring Boot starter, and AI agent runtime for [Pipelogiq](https://github.com/pipelogiq/pipelogiq). **Pipelogiq coordinates multi-stage workflows, persists state, and manages retries, leases, and schedules. Your Java workers run the business logic.**

Maven coordinates use `com.pipelogiq` (published at **`0.5.1`** on [Maven Central](https://repo.maven.apache.org/maven2/com/pipelogiq/)); Java package imports use `io.pipelogiq.sdk.*`.

**First run:** [Complete order example](docs/getting-started.md) · [Spring Boot 3 guide](docs/spring-boot.md) · [Runnable cookbook](examples/README.md) · [Interactive Java guide](https://pipelogiq.com/docs-next/java/getting-started/)

## Prerequisites and compatible versions

- **Java 17 or 21** (targets Java 17 bytecode; tested on JDK 17 and 21) and **Maven 3.9+** (or the included `./mvnw` wrapper)
- **Pipelogiq server:** documented minimum is `v0.5.0` with database migrations applied; tested combination is Community server [`v0.5.2`](https://github.com/pipelogiq/pipelogiq/releases/tag/v0.5.2) with public Maven Central `0.5.1` artifacts over HTTP and AMQP
- External API URL (`PIPELOGIQ_API_URL`, default `http://localhost:8081`) and an **application API key** (`PIPELOGIQ_API_KEY`) — see the [server Quick Start](https://github.com/pipelogiq/pipelogiq#quick-start)

## Start here (Maven Central)

Add the single recommended dependency from Maven Central for a standalone Java 17+ worker or producer (includes YAML/env configuration, typed client, and both HTTP and AMQP transports; HTTP is the default and requires no RabbitMQ connection from the application):

```xml
<dependency>
  <groupId>com.pipelogiq</groupId>
  <artifactId>pipelogiq-sdk</artifactId>
  <version>0.5.1</version>
</dependency>
```

For a **Spring Boot 3** application, add `pipelogiq-sdk-spring-boot-starter` instead (includes `pipelogiq-sdk`, auto-configuration, stage bean discovery, and managed worker lifecycle):

```xml
<dependency>
  <groupId>com.pipelogiq</groupId>
  <artifactId>pipelogiq-sdk-spring-boot-starter</artifactId>
  <version>0.5.1</version>
</dependency>
```

See [getting started](docs/getting-started.md) for the complete `pom.xml`, stage classes, worker, and producer.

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

A separate producer shares one client across submissions. Calling `.send()` alone only prints the persisted pipeline ID before stage execution finishes; the snippet below matches [`SubmitOrder.java`](docs/getting-started.md#producer-process) in the complete guide by adding a bounded `waitForCompletion(...)` check and inspecting the recorded context flag:

```java
import io.pipelogiq.sdk.Pipelogiq;
import java.math.BigDecimal;
import java.time.Duration;

// Inside a producer method; Order, ValidateOrder and RecordOrder are defined in docs/getting-started.md.
try (var client = Pipelogiq.connect("pipelogiq.yml")) {
  var created = client.pipeline("Process order")
      .idempotencyKey("demo-order-123")
      .stage(ValidateOrder.class, new Order("123", new BigDecimal("42.50")))
      .stage(RecordOrder.class)
      .send();
  var completed = client.pipelines().waitForCompletion(created.id(), Duration.ofSeconds(30));
  System.out.println("Pipeline " + completed.id() + ": " + completed.status());
  System.out.println("Recorded: " + completed.context("recorded", Boolean.class));
}
```

Pipeline drafts reuse the client and do not need closing. Independent producers can use `StageRef<T>` contracts without depending on worker classes. Spring Boot is optional; its starter discovers stage beans and manages their lifecycle.

### Recognize success

With `OrdersApp` running and [`SubmitOrder.java`](docs/getting-started.md#producer-process) (or the waiting producer snippet above) invoked against the same `PIPELOGIQ_API_URL` and `PIPELOGIQ_API_KEY`:

1. The producer prints `Pipeline <id>: COMPLETED` and `Recorded: true` (from workflow context). Note that calling `.send()` without `waitForCompletion(...)` only confirms submission, not stage execution.
2. The Pipelogiq dashboard (`http://localhost:3300`) and external API (`GET http://localhost:8081/pipelines/{id}`) show both `ValidateOrder` and `RecordOrder` completed with their outputs.

### Troubleshooting

| Symptom | Check and fix |
|---|---|
| HTTP `401` / `403` on startup or submission | Use an **application API key** in `PIPELOGIQ_API_KEY` against external API `:8081`, not dashboard login credentials or `:3300`. |
| Pipeline stays `NotStarted` or `Pending` | Confirm a live worker is connected to the same application and registers the exact `@Stage` wire names (`ValidateOrder`, `RecordOrder`). |
| AMQP worker cannot resolve `pipelogiq-rabbitmq` from the host | The server's `make compose-latest-up` registry stack keeps RabbitMQ private on the `pipelogiq` Docker network. Keep `transport: http` from the host, run the AMQP worker on `--network pipelogiq` with `PIPELOGIQ_API_URL=http://pipelogiq-app:8081`, or use `make compose-up` locally with `PIPELOGIQ_RABBITMQ_URL=amqp://guest:guest@localhost:5672/`. |
| `pipelogiq.yml` not found | Relative paths resolve from the current working directory; use an absolute path or `classpath:pipelogiq.yml`. |
| Non-web Spring Boot worker exits immediately | Set `spring.main.keep-alive: true` in `application.yml`. |
| `UnsupportedClassVersionError` | Run with Java 17 or 21 (`java -version` and `JAVA_HOME`). |

Full guide: [docs/troubleshooting.md](docs/troubleshooting.md).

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

All ten library modules and the parent POM are published at **`0.5.1`** under group `com.pipelogiq` on [Maven Central](https://repo.maven.apache.org/maven2/com/pipelogiq/). Use the first row for an ordinary plain Java application, or the second row for Spring Boot 3. Add optional integrations only when needed.

| Artifact under `com.pipelogiq`, version `0.5.1` | Kind | Purpose |
| --- | --- | --- |
| [`pipelogiq-sdk`](sdk-runtime/README.md) | **Recommended entry dependency** | Standalone facade: YAML/env configuration, worker lifecycle, typed client, HTTP and AMQP |
| [`pipelogiq-sdk-spring-boot-starter`](sdk-spring-boot-starter/README.md) | **Spring Boot 3 entry dependency** | Spring Boot 3 client beans, stage discovery, `PipelogiqStageScope`, and managed lifecycle |
| [`pipelogiq-sdk-core`](sdk-core/README.md) | Low-level / producer dependency | Typed and low-level clients, builders, execution contracts (no worker transport) |
| [`pipelogiq-sdk-http`](sdk-http/README.md) | Transport dependency | HTTP worker transport (`HttpPipelineRunner`) without RabbitMQ client |
| [`pipelogiq-sdk-amqp`](sdk-amqp/README.md) | Transport dependency | RabbitMQ/AMQP worker transport (`AmqpPipelineRunner`) |
| [`pipelogiq-sdk-agent`](sdk-agent/README.md) | Optional dependency | AI agent runtime, model routing, tools, approvals, and Telegram |
| [`pipelogiq-sdk-redis`](sdk-redis/README.md) | Optional dependency | Shared Redis session and memory stores for agents |
| [`pipelogiq-sdk-postgres`](sdk-postgres/README.md) | Optional dependency | Shared PostgreSQL session and memory stores for agents |
| [`pipelogiq-sdk-observability`](sdk-observability/README.md) | Optional dependency | Optional OpenTelemetry trace bridge and agent metric instruments |
| [`pipelogiq-sdk-testing`](sdk-testing/README.md) | Optional test dependency | Deterministic offline `AgentTestHarness` using production handlers |
| `pipelogiq-sdk-parent` (`packaging=pom`) | **Build metadata only** | Multi-module parent POM — **do not add as an application dependency**; start with `pipelogiq-sdk` or `pipelogiq-sdk-spring-boot-starter` above |

## Build from source (optional)

You do **not** need to build from source to consume `0.5.1` from Maven Central. To build or test local checkout changes into your local Maven repository instead (JDK 17 or 21):

```sh
./mvnw -B clean install
```

Run Maven commands sequentially in a checkout. Start with `./mvnw clean verify`; infrastructure tests require explicit Lab configuration. [Testing](docs/testing.md) explains the different layers and their limits. The [September 22 verification report](docs/ergonomics-verification.md) records executed checks; [earlier release evidence](docs/release-0.5.0.md) is retained separately. A skipped integration test is not a successful integration run.

[Release preparation](docs/releasing.md) and [Maven Central setup](docs/maven-central-setup.ru.md) cover publication. [Repository hygiene](docs/source-hygiene.md) covers generated artifacts and credentials.

## License

Licensed under the **MIT License** ([LICENSE](LICENSE)).

The self-hosted [Pipelogiq server](https://github.com/pipelogiq/pipelogiq) is distributed separately under the Apache-2.0 License for the Community core, with separate commercial terms in [`LICENSE-PRO.md`](https://github.com/pipelogiq/pipelogiq/blob/main/LICENSE-PRO.md). SDK licenses and server edition terms remain distinct.
