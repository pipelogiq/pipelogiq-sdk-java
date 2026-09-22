package io.pipelogiq.sdk.integration;

import static org.junit.jupiter.api.Assertions.*;

import io.pipelogiq.sdk.WorkerHandle;
import io.pipelogiq.sdk.core.PipelogiqClient;
import io.pipelogiq.sdk.core.client.PipelineStatus;
import io.pipelogiq.sdk.core.execution.Stage;
import io.pipelogiq.sdk.core.execution.StageContext;
import io.pipelogiq.sdk.core.execution.StageHandler;
import io.pipelogiq.sdk.core.execution.StageResult;
import io.pipelogiq.sdk.spring.PipelogiqProperties;
import io.pipelogiq.sdk.spring.PipelogiqStageScope;
import java.time.Duration;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.Banner;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Scope;
import org.springframework.context.annotation.ScopedProxyMode;
import org.springframework.core.env.MapPropertySource;

/** Exercises actual Boot auto-configuration discovery, Spring scope and the real Lab transports. */
@EnabledIfEnvironmentVariable(named = "PIPELOGIQ_TEST_API_URL", matches = ".+")
class LiveSpringTest {
  public record Order(String id) {}

  @ParameterizedTest
  @ValueSource(strings = {"http", "amqp"})
  @Timeout(180)
  void autoConfiguredWorkerRunsScopedBeansAndClosesWithSpring(String transport) {
    String name = "java-spring-" + transport + "-" + UUID.randomUUID().toString().substring(0, 8);
    Map<String, Object> settings =
        Map.of(
            "pipelogiq.api-url",
            System.getenv("PIPELOGIQ_TEST_API_URL"),
            "pipelogiq.api-key",
            System.getenv("PIPELOGIQ_TEST_API_KEY"),
            "pipelogiq.worker-name",
            name,
            "pipelogiq.transport",
            transport,
            "pipelogiq.startup-timeout",
            "30s",
            "pipelogiq.api-timeout",
            "20s",
            "pipelogiq.drain-grace-period",
            "5s");
    WorkerHandle worker;
    PipelogiqClient client;
    Invocations invocations;
    try (var application =
        new SpringApplicationBuilder(LabApplication.class)
            .web(WebApplicationType.NONE)
            .bannerMode(Banner.Mode.OFF)
            .logStartupInfo(false)
            .registerShutdownHook(false)
            .initializers(
                context ->
                    context
                        .getEnvironment()
                        .getPropertySources()
                        .addFirst(new MapPropertySource("pipelogiq-lab", settings)))
            .run()) {
      // The application only enables Boot auto-configuration: it never imports the SDK
      // configuration.
      worker = application.getBean(WorkerHandle.class);
      client = application.getBean(PipelogiqClient.class);
      invocations = application.getBean(Invocations.class);
      assertTrue(worker.isRunning());
      assertNull(
          application.getBean(PipelogiqProperties.class).configuration().options().rabbitMqUrl(),
          "AMQP credentials and topology must come from worker bootstrap");
      assertEquals(Set.of("JavaSpringLabRecordOrder"), worker.runner().registry().names());
      assertEquals(
          0,
          invocations.handlersCreated.get(),
          "A scoped proxy must not construct a stage at startup");

      for (int index = 0; index < 2; index++) {
        String orderId = name + "-" + index;
        var created =
            client
                .pipeline(orderId)
                .idempotencyKey(orderId)
                .stage(RecordOrder.class, new Order(orderId))
                .send();
        var completed = client.pipelines().waitForCompletion(created.id(), Duration.ofSeconds(60));
        assertEquals(PipelineStatus.COMPLETED, completed.status(), completed.toString());
        assertEquals(orderId, completed.context("recordedOrder", String.class));
        assertNotNull(completed.context("springResourceId", String.class));
      }

      assertEquals(2, invocations.executed.get());
      assertEquals(2, invocations.handlersCreated.get());
      assertEquals(2, invocations.handlersClosed.get());
      assertEquals(2, invocations.resourcesCreated.get());
      assertEquals(2, invocations.resourcesClosed.get());
      assertEquals(
          2, invocations.resourceIds.size(), "Each invocation needs a fresh dependency scope");
    }
    assertFalse(worker.isRunning());
    assertTrue(worker.completion().isDone(), "Spring shutdown must await worker shutdown");
    assertFalse(worker.completion().isCompletedExceptionally());
    assertThrows(IllegalStateException.class, () -> client.pipeline("closed-application"));
    assertEquals(
        2, invocations.handlersClosed.get(), "Shutdown must not dispose invocation beans twice");
    assertEquals(2, invocations.resourcesClosed.get());
  }

  @Configuration(proxyBeanMethods = false)
  @EnableAutoConfiguration
  public static class LabApplication {
    @Bean
    Invocations invocations() {
      return new Invocations();
    }

    @Bean
    @Scope(PipelogiqStageScope.NAME)
    InvocationResource invocationResource(Invocations invocations) {
      return new InvocationResource(invocations);
    }

    @Bean
    @Scope(value = PipelogiqStageScope.NAME, proxyMode = ScopedProxyMode.TARGET_CLASS)
    RecordOrder recordOrder(
        InvocationResource resource, PipelogiqClient client, Invocations invocations) {
      return new RecordOrder(resource, client, invocations);
    }
  }

  static final class Invocations {
    final AtomicInteger handlersCreated = new AtomicInteger();
    final AtomicInteger handlersClosed = new AtomicInteger();
    final AtomicInteger resourcesCreated = new AtomicInteger();
    final AtomicInteger resourcesClosed = new AtomicInteger();
    final AtomicInteger executed = new AtomicInteger();
    final Set<UUID> resourceIds = ConcurrentHashMap.newKeySet();
  }

  public static final class InvocationResource implements AutoCloseable {
    private final Invocations invocations;
    private final UUID id = UUID.randomUUID();
    private boolean closed;

    InvocationResource(Invocations invocations) {
      this.invocations = invocations;
      invocations.resourcesCreated.incrementAndGet();
    }

    @Override
    public void close() {
      closed = true;
      invocations.resourcesClosed.incrementAndGet();
    }
  }

  @Stage("JavaSpringLabRecordOrder")
  public static class RecordOrder implements StageHandler<Order>, AutoCloseable {
    private final InvocationResource resource;
    private final PipelogiqClient client;
    private final Invocations invocations;

    RecordOrder(InvocationResource resource, PipelogiqClient client, Invocations invocations) {
      this.resource = resource;
      this.client = client;
      this.invocations = invocations;
      invocations.handlersCreated.incrementAndGet();
    }

    @Override
    public StageResult execute(Order order, StageContext context) {
      if (resource.closed
          || client.pipelines().get(context.pipelineId()).id() != context.pipelineId())
        return StageResult.invalidState("Spring invocation dependencies are not available");
      invocations.executed.incrementAndGet();
      invocations.resourceIds.add(resource.id);
      context.put("recordedOrder", order.id()).put("springResourceId", resource.id.toString());
      return StageResult.success();
    }

    @Override
    public void close() {
      invocations.handlersClosed.incrementAndGet();
    }
  }
}
