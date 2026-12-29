# Spring Boot integration

The optional `pipelogiq-sdk-spring-boot-starter` integrates a dedicated worker service with Spring Boot 3. Its source dependency is Boot 3.5.16; plain Java workers do not require Spring. Add it to the worker application:

```xml
<dependency>
  <groupId>com.pipelogiq</groupId>
  <artifactId>pipelogiq-sdk-spring-boot-starter</artifactId>
  <version>0.5.1</version>
</dependency>
```

The starter includes `pipelogiq-sdk`, so you do not also need individual HTTP/AMQP dependencies. Version `0.5.1` resolves directly from [Maven Central](https://repo.maven.apache.org/maven2/com/pipelogiq/pipelogiq-sdk-spring-boot-starter/) (for offline or local checkout builds, run `./mvnw -pl sdk-spring-boot-starter -am install`). See the [compilable Spring example](../examples/README.md).

## Configure and register stage beans

Put settings in `src/main/resources/application.yml`:

```yaml
spring:
  main:
    keep-alive: true
pipelogiq:
  api-url: ${PIPELOGIQ_API_URL:http://localhost:8081}
  api-key: ${PIPELOGIQ_API_KEY}
  worker-name: orders-spring
  environment: development
  transport: http
  max-concurrency: 4
```

`spring.main.keep-alive: true` keeps this standalone, non-web worker process alive after startup. Deploy it as a continuously running service. The SDK's background threads alone do not keep a headless JVM alive.

Spring property sources and precedence apply. See [configuration](configuration.md#spring-boot-differences) for environment aliases and the Spring-only `auto-startup` setting.

Use the stages from [getting started](getting-started.md), registering them as beans. Place the application class in the same `example` package:

```java
package example;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Import;

@SpringBootApplication
@Import({ValidateOrder.class, RecordOrder.class})
public class OrdersApplication {
  public static void main(String[] args) {
    SpringApplication.run(OrdersApplication.class, args);
  }
}
```

`@Component`, `@Bean` and `@Import` are all valid ways to supply stage beans. `@Stage` supplies the wire name; it does **not** register a Spring bean. The starter discovers `StageHandler` beans, resolves their target metadata, registers them and owns worker startup/shutdown. Do not register the same wire name twice.

When there are no stage beans, the application has only API/typed client beans and no worker. Use that configuration in a separate producer application, such as a web API, while the dedicated worker service executes its submitted work.

## Use the client in a separate Spring producer

Add this service to a different Spring application with no stage beans. Share the DTO and stable stage contracts; do not import the worker implementations into the producer context:

```java
package example;

import io.pipelogiq.sdk.core.PipelogiqClient;
import io.pipelogiq.sdk.core.client.PipelineResponse;
import io.pipelogiq.sdk.core.client.StageRef;
import org.springframework.stereotype.Service;

@Service
public final class OrderSubmission {
  private static final StageRef<Order> VALIDATE = StageRef.of("ValidateOrder", Order.class);
  private static final StageRef<Void> RECORD = StageRef.noInput("RecordOrder");
  private final PipelogiqClient client;

  public OrderSubmission(PipelogiqClient client) {
    this.client = client;
  }

  public PipelineResponse submit(Order order) {
    return client.pipeline("Process order")
        .idempotencyKey("order-" + order.orderId())
        .stage(VALIDATE, order)
        .stage(RECORD)
        .send();
  }
}
```

This service belongs to the producer application, not the worker service above. Spring owns the injected client. Do not use try-with-resources around it in a request handler. Asynchronous methods can return the corresponding `CompletableFuture`; see [typed workflows](workflows.md).

## Choose bean lifetimes

| Bean scope | Execution behavior |
| --- | --- |
| Singleton (default) | Shared across attempts and concurrent calls; Spring owns application lifetime |
| Prototype stage | A fresh stage is obtained per attempt; the starter destroys that stage after execution |
| `PipelogiqStageScope.NAME` | A fresh invocation scope for the handler and all dependencies using that same scope |

A prototype stage alone does not automatically make its dependencies invocation-scoped or arrange cleanup of unrelated prototype dependencies. Use the provided stage scope for a resource graph that should open and close together.

The following three public classes go in separate files in your application's scanned package. They are a complete scope illustration; `InvocationResource` represents a per-attempt resource:

```java
package example;

public class InvocationResource implements AutoCloseable {
  public String value() { return "ready"; }
  @Override public void close() { /* Close your invocation resource here. */ }
}
```

```java
package example;

import io.pipelogiq.sdk.core.execution.NoInputStageHandler;
import io.pipelogiq.sdk.core.execution.Stage;
import io.pipelogiq.sdk.core.execution.StageContext;
import io.pipelogiq.sdk.core.execution.StageResult;
import io.pipelogiq.sdk.spring.PipelogiqStageScope;
import org.springframework.context.annotation.Scope;
import org.springframework.stereotype.Component;

@Component
@Scope(PipelogiqStageScope.NAME)
@Stage("ScopedWork")
public class ScopedWork implements NoInputStageHandler {
  private final InvocationResource resource;
  public ScopedWork(InvocationResource resource) { this.resource = resource; }
  @Override public StageResult execute(StageContext context) {
    return StageResult.success(resource.value());
  }
}
```

Register the resource with an explicit destruction method:

```java
package example;

import io.pipelogiq.sdk.spring.PipelogiqStageScope;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Scope;

@Configuration(proxyBeanMethods = false)
public class InvocationConfiguration {
  @Bean(destroyMethod = "close")
  @Scope(PipelogiqStageScope.NAME)
  public InvocationResource invocationResource() { return new InvocationResource(); }
}
```

The starter opens/closes the scope, while Spring's destruction metadata controls each bean's callback. Avoid requesting an invocation-scoped bean outside an executing stage. Scoped proxies are supported; use proxy-compatible classes/interfaces according to normal Spring rules.

## Lifecycle and customization

Startup uses Spring `SmartLifecycle`: handlers/dependencies are available before the worker connects; shutdown stops the worker before dependent beans are destroyed. Readiness failures fail startup. A closed handle is terminal; create a new application context/worker to restart.

`pipelogiq.auto-startup: false` is useful for controlled tests. It prevents automatic lifecycle start; it does not remove beans. Tests may start the provided `PipelogiqWorkerLifecycle` explicitly when needed. Do not use this as a production hosting mode, and do not combine Spring hosting with standalone `.run()` or a second shutdown hook.

The auto-configuration backs off when a matching `PipelogiqApiClient`, `PipelogiqClient` or `WorkerHandle` bean exists. Override only what your application owns, and preserve shutdown ordering. A custom low-level client can supply Java HTTP TLS/proxy configuration. A custom worker can register [agent handlers](advanced-runtime.md#agent-construction) in addition to application stages; the starter discovers stage beans, not an arbitrary `AgentRuntime` bean automatically.
