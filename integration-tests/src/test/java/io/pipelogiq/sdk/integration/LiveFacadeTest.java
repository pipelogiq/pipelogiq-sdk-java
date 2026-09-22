package io.pipelogiq.sdk.integration;

import static org.junit.jupiter.api.Assertions.*;

import io.pipelogiq.sdk.Pipelogiq;
import io.pipelogiq.sdk.PipelogiqConfig;
import io.pipelogiq.sdk.core.client.*;
import io.pipelogiq.sdk.core.execution.*;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** The documented facade against the real server, including bootstrap-supplied AMQP credentials. */
@EnabledIfEnvironmentVariable(named = "PIPELOGIQ_TEST_API_URL", matches = ".+")
class LiveFacadeTest {
  @TempDir Path directory;
  static final AtomicInteger closed = new AtomicInteger();

  public record Order(String id) {}

  @Stage("JavaFacadeValidateOrder")
  public static final class ValidateOrder implements StageHandler<Order>, AutoCloseable {
    @Override
    public StageResult execute(Order input, StageContext context) {
      // Stages share the worker's client; business code never constructs an API transport.
      var current = context.pipelogiq().pipelines().get(context.pipelineId());
      if (current.id() != context.pipelineId())
        return StageResult.validationError("Wrong pipeline");
      context.put("validatedOrder", input);
      return StageResult.success();
    }

    @Override
    public void close() {
      closed.incrementAndGet();
    }
  }

  @Stage("JavaFacadeRecordOrder")
  public static final class RecordOrder implements NoInputStageHandler {
    @Override
    public StageResult execute(StageContext context) {
      Order order = context.require("validatedOrder", Order.class);
      context.put("recorded", order.id());
      return StageResult.success();
    }
  }

  @ParameterizedTest
  @ValueSource(strings = {"http", "amqp"})
  @Timeout(150)
  void oneConfigAndSameClassesCoverBothTransports(String transport) throws Exception {
    String name = "java-facade-" + transport + "-" + UUID.randomUUID().toString().substring(0, 8);
    Path file = directory.resolve("pipelogiq.yml");
    Files.writeString(
        file,
        """
        pipelogiq:
          api-url: ${LAB_API_URL}
          api-key: ${LAB_API_KEY}
          worker-name: ${LAB_WORKER_NAME}
          transport: ${LAB_TRANSPORT}
          drain-grace-period: 5s
        """);
    var configuration =
        PipelogiqConfig.load(
            file.toString(),
            Map.of(
                "LAB_API_URL",
                System.getenv("PIPELOGIQ_TEST_API_URL"),
                "LAB_API_KEY",
                System.getenv("PIPELOGIQ_TEST_API_KEY"),
                "LAB_WORKER_NAME",
                name,
                "LAB_TRANSPORT",
                transport));
    assertNull(configuration.options().rabbitMqUrl(), "AMQP must obtain its URL through bootstrap");
    int disposedBefore = closed.get();
    try (var worker =
        Pipelogiq.worker()
            .config(configuration)
            .stages(ValidateOrder.class, RecordOrder.class)
            .start()) {
      assertTrue(worker.isRunning()); // start() includes the readiness barrier.
      var client = worker.client();
      var draft =
          client
              .pipeline(name)
              .idempotencyKey(name)
              .stage(ValidateOrder.class, new Order(name))
              .stage(RecordOrder.class);
      var created = draft.send();
      assertEquals(created.id(), draft.sendAsync().get().id());
      var done = client.pipelines().waitForCompletion(created.id(), Duration.ofSeconds(60));
      assertEquals(PipelineStatus.COMPLETED, done.status(), done.toString());
      assertEquals(name, done.context("recorded", String.class));
      assertEquals(new Order(name), done.context("validatedOrder", Order.class));
      assertEquals(2, done.stages().size());
      assertEquals(disposedBefore + 1, closed.get());

      String schedule = name + "-scheduled";
      client
          .schedule(schedule)
          .cron("0 9 * * 1-5", "Europe/Tallinn")
          .overlapPolicy(OverlapPolicy.SKIP)
          .catchup(CatchupPolicy.ONE)
          .stage(ValidateOrder.class, new Order(schedule))
          .stage(RecordOrder.class)
          .apply();
      try {
        assertEquals(ScheduleStatus.PAUSED, client.schedules().pause(schedule).status());
        assertEquals(ScheduleStatus.ACTIVE, client.schedules().resume(schedule).status());
        assertEquals("Europe/Tallinn", client.schedules().get(schedule).timeZone());
        long scheduledPipeline = client.schedules().trigger(schedule).pipelineId();
        var scheduled =
            client
                .pipelines()
                .waitForCompletionAsync(scheduledPipeline, Duration.ofSeconds(60))
                .get();
        assertEquals(PipelineStatus.COMPLETED, scheduled.status());
        assertEquals(schedule, scheduled.context("recorded", String.class));
        assertFalse(client.schedules().history(schedule).runs().isEmpty());
      } finally {
        client.schedules().archive(schedule);
      }
    }
  }
}
