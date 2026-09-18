package io.pipelogiq.sdk.integration;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.JsonNode;
import io.pipelogiq.sdk.amqp.AmqpPipelineRunner;
import io.pipelogiq.sdk.core.*;
import io.pipelogiq.sdk.core.api.*;
import io.pipelogiq.sdk.core.builders.*;
import io.pipelogiq.sdk.core.execution.*;
import io.pipelogiq.sdk.http.HttpPipelineRunner;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

@EnabledIfEnvironmentVariable(named = "PIPELOGIQ_TEST_API_URL", matches = ".+")
class LiveCoreTest {
  record Step(String step, String handler) {}

  static PipelogiqOptions options(String name) {
    return PipelogiqOptions.builder()
        .apiUrl(System.getenv("PIPELOGIQ_TEST_API_URL"))
        .apiKey(System.getenv("PIPELOGIQ_TEST_API_KEY"))
        .workerName(name)
        .rabbitMqUrl(System.getenv("PIPELOGIQ_TEST_RABBITMQ_URL"))
        .apiTimeout(Duration.ofSeconds(20))
        .build();
  }

  static WorkerRunner worker(String transport, PipelogiqOptions options) {
    return transport.equals("http")
        ? new HttpPipelineRunner(options)
        : new AmqpPipelineRunner(options);
  }

  static JsonNode waitPipeline(PipelogiqApiClient api, long id, CompletableFuture<Void> running)
      throws Exception {
    Instant deadline = Instant.now().plusSeconds(90);
    JsonNode last = null;
    while (Instant.now().isBefore(deadline)) {
      if (running.isDone()) {
        running.get();
        fail("Worker stopped prematurely");
      }
      last = api.getPipeline(id);
      String status = last.path("status").asText();
      if (List.of("Completed", "Failed", "Cancelled").contains(status)) return last;
      Thread.sleep(150);
    }
    fail(
        "Pipeline "
            + id
            + " timed out; status="
            + (last == null ? "missing" : last.path("status").asText()));
    return null;
  }

  static JsonNode waitStatus(PipelogiqApiClient api, long id, String wanted) throws Exception {
    Instant deadline = Instant.now().plusSeconds(60);
    while (Instant.now().isBefore(deadline)) {
      JsonNode p = api.getPipeline(id);
      if (p.path("status").asText().equals(wanted)
          || java.util.stream.StreamSupport.stream(p.path("stages").spliterator(), false)
              .anyMatch(s -> s.path("status").asText().equals(wanted))) return p;
      Thread.sleep(150);
    }
    throw new AssertionError("Expected " + wanted + " for pipeline " + id);
  }

  @ParameterizedTest
  @ValueSource(strings = {"http", "amqp"})
  @Timeout(180)
  void fullCoreRoundTrip(String transport) throws Exception {
    String name = "java-" + transport + "-" + UUID.randomUUID().toString().substring(0, 8);
    var options = options(name);
    var order = new CopyOnWriteArrayList<String>();
    var scopes = new ConcurrentHashMap<UUID, Boolean>();
    var disposed = new AtomicInteger();
    var executions = ConcurrentHashMap.<String>newKeySet();
    class Handler implements StageHandler<Step>, AutoCloseable {
      final UUID scope = UUID.randomUUID();

      public StageResult execute(Step input, StageContext context) {
        try {
          return checkStep(input, context);
        } catch (AssertionError failure) {
          return StageResult.validationError("Lab assertion: " + failure.getMessage());
        }
      }

      private StageResult checkStep(Step input, StageContext context) {
        order.add(input.step());
        scopes.put(scope, true);
        assertNotNull(context.executionId());
        assertTrue(executions.add(context.executionId()));
        assertEquals(context.traceparent(), TraceContext.current().traceparent());
        if (input.step().equals("event")) return StageResult.success("event");
        if (input.step().equals("mixed-first")) {
          context.put("mixed-order", "first");
          return StageResult.success("first");
        }
        if (input.step().equals("mixed-last")) {
          assertEquals("event", context.get("mixed-order"));
          return StageResult.success("last");
        }
        assertEquals("unchanged", context.get("stable"));
        if (input.step().equals("first")) {
          assertEquals("lab-original-secret", context.get("secret"));
          context
              .put("forwarded", "persisted")
              .remove("removeMe")
              .put("secret", "lab-updated-secret");
          context.logInfo("lab-original-secret lab-updated-secret");
          return StageResult.success("lab-original-secret lab-updated-secret");
        }
        assertEquals("persisted", context.get("forwarded"));
        assertNull(context.get("removeMe"));
        if (input.step().equals("retry") && context.attempt() == 1)
          return StageResult.upstreamError("try again");
        if (input.step().equals("verify")) {
          assertEquals("lab-updated-secret", context.get("secret"));
          context.remove("secret");
          return StageResult.success("verified")
              .append(
                  PipelineBuilder.stage(
                      "appended",
                      input.handler(),
                      new Step("appended", input.handler()),
                      null,
                      false));
        }
        if (input.step().equals("appended")) assertNull(context.get("secret"));
        return StageResult.success("ok");
      }

      public void close() {
        disposed.incrementAndGet();
      }
    }
    String schedule = name + "-schedule";
    try (var api = new PipelogiqApiClient(options);
        var runner = worker(transport, options)) {
      runner
          .register(name, Step.class, Handler::new)
          .registerInstance(
              name + "-event",
              Void.class,
              (v, c) -> {
                assertEquals("first", c.get("mixed-order"));
                c.put("mixed-order", "event");
                order.add("mixed-event");
                return StageResult.success("event");
              });
      CompletableFuture<Void> running = runner.start();
      runner.awaitReady(Duration.ofSeconds(30));
      try (var builder =
          PipelineBuilder.create(name, api)
              .withIdempotencyKey(name)
              .addLabel("suite", "java-lab")
              .addLabel("transport", transport)
              .addContextItem("stable", "unchanged")
              .addContextItem("removeMe", "temporary")
              .addSensitiveContextItem("secret", "lab-original-secret")
              .withAction("first", name, new Step("first", name))
              .withAction(
                  "retry",
                  name,
                  new Step("retry", name),
                  new StageOptions().maxRetries(1).retryInterval(1).backoff("fixed"))
              .withAction("verify", name, new Step("verify", name))) {
        JsonNode created = builder.send(), duplicate = builder.send();
        long id = created.path("id").asLong();
        assertTrue(id > 0);
        assertEquals(id, duplicate.path("id").asLong());
        assertTrue(duplicate.path("wasExisting").asBoolean());
        assertEquals(id, api.getPipelineByIdempotencyKey(name).path("id").asLong());
        JsonNode done = waitPipeline(api, id, running);
        assertEquals("Completed", done.path("status").asText(), done.toString());
        assertEquals(4, done.path("stages").size());
        assertEquals(List.of("first", "retry", "retry", "verify", "appended"), order);
        assertEquals(5, scopes.size());
        assertEquals(5, disposed.get());
        String publicJson = done.toString();
        assertFalse(publicJson.contains("lab-original-secret"));
        assertFalse(publicJson.contains("lab-updated-secret"));
        assertTrue(publicJson.contains("[REDACTED]"));
        for (JsonNode item : done.path("pipelineContextItems"))
          assertFalse(List.of("secret", "removeMe").contains(item.path("key").asText()));
      }
      try (var builder =
          ScheduleBuilder.create(schedule, api)
              .every(Duration.ofHours(12))
              .overlapPolicy("Skip")
              .catchup("One", null)
              .jitter(Duration.ofSeconds(1))
              .withAction("event", name, new Step("event", name))
              .addSensitiveContextItem("secret", "lab-original-secret")) {
        JsonNode first = builder.apply(), second = builder.apply();
        assertEquals(first.path("definitionVersion"), second.path("definitionVersion"));
        assertEquals(first.path("nextRunAt"), second.path("nextRunAt"));
        try {
          assertFalse(api.getSchedule(schedule).toString().contains("lab-original-secret"));
          assertEquals("Paused", api.pauseSchedule(schedule).path("status").asText());
          assertEquals("Active", api.resumeSchedule(schedule).path("status").asText());
          JsonNode fired = api.triggerSchedule(schedule, null);
          long id = fired.path("pipelineId").asLong();
          assertTrue(id > 0);
          assertEquals("Completed", waitPipeline(api, id, running).path("status").asText());
          assertTrue(api.scheduleRuns(schedule, null, 20).path("runs").size() > 0);
        } finally {
          api.archiveSchedule(schedule);
        }
      }
      JsonNode event =
          Json.object()
              .put("name", name + "-event")
              .set(
                  "stages",
                  Json.value(
                      List.of(
                          PipelineBuilder.stage(
                              "standalone", name, new Step("event", name), null, true))));
      assertEquals(
          "Completed",
          waitPipeline(
                  api,
                  api.createPipeline((com.fasterxml.jackson.databind.node.ObjectNode) event)
                      .path("id")
                      .asLong(),
                  running)
              .path("status")
              .asText());
      try (var mixed =
          PipelineBuilder.create(name + "-mixed", api)
              .withAction("first", name, new Step("mixed-first", name))
              .asEvent("event", name + "-event")
              .withAction("last", name, new Step("mixed-last", name))) {
        assertEquals(
            "Completed",
            waitPipeline(api, mixed.send().path("id").asLong(), running).path("status").asText());
        assertEquals(
            List.of("mixed-first", "mixed-event", "mixed-last"),
            order.stream().filter(x -> x.startsWith("mixed-")).toList());
      }
      assertEquals(
          "java lab complete",
          LogBuilder.create("Information", "java lab complete", api)
              .addLabel("suite", "java-lab")
              .send()
              .path("message")
              .asText());
      runner.stop(Duration.ofSeconds(5));
      running.get(10, TimeUnit.SECONDS);
    }
  }

  @Test
  @Timeout(150)
  void clockSchedulesCronIntervalAndOnce() throws Exception {
    String name = "java-clock-" + UUID.randomUUID().toString().substring(0, 8);
    var options = options(name);
    var schedules = new ArrayList<String>();
    try (var api = new PipelogiqApiClient(options);
        var runner = new HttpPipelineRunner(options)) {
      runner.registerInstance(name, String.class, (input, context) -> StageResult.success(input));
      var running = runner.start();
      runner.awaitReady(Duration.ofSeconds(30));
      try {
        for (String kind : List.of("once", "interval", "cron")) {
          String schedule = name + "-" + kind;
          try (var b = ScheduleBuilder.create(schedule, api).withAction("clock", name, "tick")) {
            switch (kind) {
              case "once" -> b.runOnceAt(Instant.now().plusSeconds(3));
              case "interval" -> b.every(Duration.ofSeconds(10));
              default -> b.cron("* * * * *", "UTC");
            }
            assertFalse(b.apply().path("nextRunAt").isNull());
            schedules.add(schedule);
          }
        }
        for (String schedule : schedules) {
          Instant deadline = Instant.now().plusSeconds(80);
          JsonNode run = null;
          while (Instant.now().isBefore(deadline) && run == null) {
            for (JsonNode row : api.scheduleRuns(schedule, null, 20).path("runs"))
              if (row.path("pipelineId").asLong() > 0) {
                run = row;
                break;
              }
            if (run == null) Thread.sleep(200);
          }
          assertNotNull(run, "Schedule never fired: " + schedule);
          assertEquals(
              "Completed",
              waitPipeline(api, run.path("pipelineId").asLong(), running).path("status").asText());
          assertFalse(
              Instant.parse(run.path("firedAt").asText())
                  .isBefore(Instant.parse(run.path("scheduledFor").asText())));
          if (schedule.endsWith("once"))
            assertEquals("Archived", api.getSchedule(schedule).path("status").asText());
          else api.pauseSchedule(schedule);
        }
      } finally {
        for (String schedule : schedules) api.archiveSchedule(schedule);
      }
    }
  }
}
