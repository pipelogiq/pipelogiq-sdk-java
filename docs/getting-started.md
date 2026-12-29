# First worker and pipeline

This example has two processes: a continuously running worker service executes stages, while a separate producer submits a pipeline. Keep this separation in production. Both connect to an existing Pipelogiq application, and the server persists work and decides which stage executes next.

## Prerequisites and dependency

Use JDK 17 or 21, Maven 3.9+, a reachable Pipelogiq server (documented minimum `v0.5.0` with migrations; tested combination Community server `v0.5.2` with SDK `0.5.1`), and an application API key issued by that server. The repository targets Java 17 bytecode. HTTP transport needs no direct RabbitMQ connection from the application.

Version **`0.5.1`** is published on [Maven Central](https://repo.maven.apache.org/maven2/com/pipelogiq/pipelogiq-sdk/) — a consumer project can restore it directly without cloning this repository.

For a new consumer project, use this `pom.xml`:

```xml
<project xmlns="http://maven.apache.org/POM/4.0.0"
         xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"
         xsi:schemaLocation="http://maven.apache.org/POM/4.0.0 https://maven.apache.org/xsd/maven-4.0.0.xsd">
  <modelVersion>4.0.0</modelVersion>
  <groupId>example</groupId>
  <artifactId>orders</artifactId>
  <version>1.0-SNAPSHOT</version>
  <properties>
    <maven.compiler.release>17</maven.compiler.release>
    <project.build.sourceEncoding>UTF-8</project.build.sourceEncoding>
  </properties>
  <dependencies>
    <dependency>
      <groupId>com.pipelogiq</groupId>
      <artifactId>pipelogiq-sdk</artifactId>
      <version>0.5.1</version>
    </dependency>
  </dependencies>
  <build>
    <plugins>
      <plugin>
        <groupId>org.apache.maven.plugins</groupId>
        <artifactId>maven-compiler-plugin</artifactId>
        <version>3.14.0</version>
      </plugin>
    </plugins>
  </build>
</project>
```

**Building from source (optional)** — For local changes, run `./mvnw install` from the SDK repository root. The wrapper, plugins and third-party dependencies must be available before an offline build. Use `./mvnw -o install` only after priming the cache.

Alternatively run the repository's [examples module](../examples/README.md), which contains the maintained, compilable applications. Its shortest producer is [CreateOrder.java](../examples/src/main/java/io/pipelogiq/sdk/examples/CreateOrder.java); the cookbook adds argument-driven inspection, retries, independent contracts and schedule management.

## Connection configuration

Create `pipelogiq.yml` in the consumer project's working directory:

```yaml
pipelogiq:
  api-url: ${PIPELOGIQ_API_URL:http://localhost:8081}
  api-key: ${PIPELOGIQ_API_KEY}
  worker-name: orders-java
  environment: development
  transport: http
  max-concurrency: 4
```

Set `PIPELOGIQ_API_URL` and `PIPELOGIQ_API_KEY` in each process environment. Keep the key out of source control. Relative configuration paths resolve from the working directory; use `classpath:pipelogiq.yml` for a resource placed in `src/main/resources`. See [configuration](configuration.md) for overrides and duration options.

## Input and stages

Place each public type in its own file under `src/main/java/example/`.

`Order.java`:

```java
package example;

import java.math.BigDecimal;

public record Order(String orderId, BigDecimal amount) {}
```

`ValidateOrder.java`:

```java
package example;

import io.pipelogiq.sdk.core.execution.Stage;
import io.pipelogiq.sdk.core.execution.StageContext;
import io.pipelogiq.sdk.core.execution.StageHandler;
import io.pipelogiq.sdk.core.execution.StageResult;

@Stage("ValidateOrder")
public final class ValidateOrder implements StageHandler<Order> {
  @Override
  public StageResult execute(Order order, StageContext context) {
    if (order == null || order.amount() == null || order.amount().signum() <= 0) {
      return StageResult.validationError("Amount must be positive");
    }
    context.put("validatedOrder", order);
    return StageResult.success();
  }
}
```

`RecordOrder.java`:

```java
package example;

import io.pipelogiq.sdk.core.execution.NoInputStageHandler;
import io.pipelogiq.sdk.core.execution.Stage;
import io.pipelogiq.sdk.core.execution.StageContext;
import io.pipelogiq.sdk.core.execution.StageResult;

@Stage("RecordOrder")
public final class RecordOrder implements NoInputStageHandler {
  @Override
  public StageResult execute(StageContext context) {
    Order order = context.require("validatedOrder", Order.class);
    context.put("recorded", true);
    return StageResult.success("Recorded demo order " + order.orderId());
  }
}
```

This demo records a context flag. A real database write or payment belongs in your service and must be idempotent across execution attempts. `@Stage` keeps the wire handler name stable when Java classes are renamed. The first stage has a JSON input; the second reads the resulting shared context.

## Worker process

`OrdersApp.java`:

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

Registration creates a new handler per attempt using its accessible no-argument constructor. `.run()` connects, waits for readiness and blocks until shutdown. Ctrl+C/SIGTERM stops intake, drains active work within the configured grace period and closes owned resources. [Worker factories](workers.md) add constructor injection when needed.

## Producer process

`SubmitOrder.java`:

```java
package example;

import io.pipelogiq.sdk.Pipelogiq;
import java.math.BigDecimal;
import java.time.Duration;

public final class SubmitOrder {
  public static void main(String[] args) {
    try (var client = Pipelogiq.connect("pipelogiq.yml")) {
      var created = client.pipeline("Process order")
          .idempotencyKey("demo-order-123")
          .label("source", "getting-started")
          .stage(ValidateOrder.class, new Order("123", new BigDecimal("42.50")))
          .stage(RecordOrder.class)
          .send();
      var completed = client.pipelines().waitForCompletion(created.id(), Duration.ofSeconds(30));
      System.out.println("Pipeline " + completed.id() + ": " + completed.status());
      System.out.println("Recorded: " + completed.context("recorded", Boolean.class));
    }
  }
}
```

Inside the consumer project, compile and create a runtime classpath:

```sh
mvn compile dependency:build-classpath -Dmdep.outputFile=target/classpath.txt
java -cp "target/classes:$(cat target/classpath.txt)" example.OrdersApp
```

Leave that terminal running; it represents the independently deployed worker service. In another terminal, with the same working directory and connection environment, run the producer. In production the producer normally lives in an API service, scheduled job or another application and never starts the worker:

```sh
java -cp "target/classes:$(cat target/classpath.txt)" example.SubmitOrder
```

These are POSIX shell commands; Windows uses `;` as the classpath separator. Expected result: a pipeline ID, terminal status `COMPLETED` and `Recorded: true`. A terminal failure also ends the wait; inspect `status()` and `stages()` rather than assuming the wait means success. Running the producer again with the same key reuses the existing pipeline. Use a new business key to create another operation.

No registered worker means the pipeline can remain pending; a bounded wait eventually times out locally. The timeout does not cancel durable server work. To cancel it, call `client.pipelines().cancel(id)` explicitly.

Next: [typed pipelines](workflows.md), [schedules](schedules.md), or [Spring Boot](spring-boot.md).
