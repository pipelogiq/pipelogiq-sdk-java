package io.pipelogiq.sdk.integration;

import static org.junit.jupiter.api.Assertions.*;

import io.pipelogiq.sdk.core.*;
import io.pipelogiq.sdk.core.api.*;
import io.pipelogiq.sdk.core.builders.*;
import io.pipelogiq.sdk.core.execution.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

@EnabledIfEnvironmentVariable(named = "PIPELOGIQ_TEST_API_URL", matches = ".+")
class LiveFailureTest {
  record Input(String mode) {}

  @ParameterizedTest
  @ValueSource(strings = {"http", "amqp"})
  @Timeout(180)
  void failuresCancellationApprovalAndParallelContext(String transport) throws Exception {
    String name = "java-failure-" + transport + "-" + UUID.randomUUID().toString().substring(0, 8);
    var options =
        PipelogiqOptions.builder()
            .apiUrl(System.getenv("PIPELOGIQ_TEST_API_URL"))
            .apiKey(System.getenv("PIPELOGIQ_TEST_API_KEY"))
            .rabbitMqUrl(System.getenv("PIPELOGIQ_TEST_RABBITMQ_URL"))
            .workerName(name)
            .leaseRenewInterval(Duration.ofMillis(250))
            .build();
    AtomicInteger typedCalls = new AtomicInteger(), afterCalls = new AtomicInteger();
    AtomicBoolean cancellationStarted = new AtomicBoolean(),
        cancellationObserved = new AtomicBoolean(),
        timeoutObserved = new AtomicBoolean();
    CountDownLatch branches = new CountDownLatch(2);
    List<String> completed = new CopyOnWriteArrayList<>();
    try (var api = new PipelogiqApiClient(options);
        var worker = LiveCoreTest.worker(transport, options)) {
      worker.register(
          name,
          Input.class,
          () ->
              (input, context) -> {
                typedCalls.incrementAndGet();
                switch (input.mode()) {
                  case "timeout":
                    try {
                      while (true) {
                        context.throwIfCancelled();
                        Thread.sleep(10);
                      }
                    } finally {
                      timeoutObserved.set(true);
                    }
                  case "cancel":
                    cancellationStarted.set(true);
                    try {
                      while (true) {
                        context.throwIfCancelled();
                        Thread.sleep(10);
                      }
                    } finally {
                      cancellationObserved.set(true);
                    }
                  case "gate":
                    return StageResult.waitingForApproval("Approve this action.");
                  case "root":
                    return StageResult.success("root").context("stable", "unchanged");
                  case "join":
                    assertEquals("A", context.get("branchA"));
                    assertEquals("B", context.get("branchB"));
                    assertEquals("unchanged", context.get("stable"));
                    assertNull(context.get("removeMe"));
                    completed.add("join");
                    return StageResult.success("merged");
                  default:
                    afterCalls.incrementAndGet();
                    return StageResult.success("after");
                }
              });
      worker.register(
          name + "-a",
          Void.class,
          () ->
              (input, context) -> {
                branches.countDown();
                assertTrue(
                    branches.await(8, TimeUnit.SECONDS), "Branches did not execute concurrently");
                Thread.sleep(500);
                context.remove("removeMe");
                completed.add("a");
                return StageResult.success("A").context("branchA", "A");
              });
      worker.register(
          name + "-b",
          Void.class,
          () ->
              (input, context) -> {
                branches.countDown();
                assertTrue(
                    branches.await(8, TimeUnit.SECONDS), "Branches did not execute concurrently");
                completed.add("b");
                return StageResult.success("B").context("branchB", "B");
              });
      var running = worker.start();
      worker.awaitReady(Duration.ofSeconds(30));

      try (var builder =
          PipelineBuilder.create(name + "-validation", api)
              .withAction(
                  "invalid", name, null, new StageOptions().maxRetries(3).retryInterval(1))) {
        var done = LiveCoreTest.waitPipeline(api, builder.send().path("id").asLong(), running);
        assertEquals("Failed", done.path("status").asText());
        assertEquals(0, typedCalls.get());
        var stage = done.path("stages").get(0);
        assertEquals("VALIDATION_ERROR", stage.path("lastErrorCode").asText());
        assertEquals(1, stage.path("attempt").asInt());
        assertEquals("terminal", stage.path("failureDisposition").asText());
      }
      try (var builder =
          PipelineBuilder.create(name + "-timeout", api)
              .withAction(
                  "timeout",
                  name,
                  new Input("timeout"),
                  new StageOptions().timeOut(1).maxRetries(0))) {
        var done = LiveCoreTest.waitPipeline(api, builder.send().path("id").asLong(), running);
        assertEquals("Failed", done.path("status").asText());
        assertEquals("TIMEOUT", done.path("stages").get(0).path("lastErrorCode").asText());
        await(timeoutObserved::get);
      }
      try (var builder =
          PipelineBuilder.create(name + "-cancel", api)
              .withAction("cancel", name, new Input("cancel"))
              .withAction("must-not-run", name, new Input("after"))) {
        long id = builder.send().path("id").asLong();
        await(cancellationStarted::get);
        api.cancelPipeline(id);
        var done = LiveCoreTest.waitPipeline(api, id, running);
        assertEquals("Cancelled", done.path("status").asText());
        await(cancellationObserved::get);
        assertEquals(0, afterCalls.get());
      }
      try (var builder =
          PipelineBuilder.create(name + "-parallel", api)
              .addContextItem("removeMe", "old")
              .withAction("root", name, new Input("root"))
              .withAction("A", name + "-a", null, new StageOptions().dependsOn("root"))
              .withAction("B", name + "-b", null, new StageOptions().dependsOn("root"))
              .withAction(
                  "join", name, new Input("join"), new StageOptions().dependsOn("A", "B"))) {
        var done = LiveCoreTest.waitPipeline(api, builder.send().path("id").asLong(), running);
        assertEquals("Completed", done.path("status").asText(), done.toString());
        assertEquals(List.of("b", "a", "join"), completed);
        assertFalse(done.path("pipelineContextItems").findValuesAsText("key").contains("removeMe"));
      }
      try (var builder =
          PipelineBuilder.create(name + "-approval", api)
              .withAction("gate", name, new Input("gate"))
              .withAction("after", name, new Input("after"))) {
        long id = builder.send().path("id").asLong();
        var waiting = LiveCoreTest.waitStatus(api, id, "WaitingForApproval");
        long gate = waiting.path("stages").get(0).path("id").asLong();
        assertEquals(0, afterCalls.get());
        api.appendStages(
            id,
            List.of(PipelineBuilder.stage("api-appended", name, new Input("after"), null, false)));
        api.resumeStage(gate, true, null);
        api.resumeStage(gate, true, null);
        var conflict =
            assertThrows(
                ApiException.class, () -> api.resumeStage(gate, false, "Conflicting decision"));
        assertEquals(409, conflict.statusCode());
        var done = LiveCoreTest.waitPipeline(api, id, running);
        assertEquals("Completed", done.path("status").asText());
        assertEquals(3, done.path("stages").size());
        assertEquals(2, afterCalls.get());
      }
      try (var builder =
          PipelineBuilder.create(name + "-rejection", api)
              .withAction("gate", name, new Input("gate"))
              .withAction("must-not-run", name, new Input("after"))) {
        long id = builder.send().path("id").asLong();
        var waiting = LiveCoreTest.waitStatus(api, id, "WaitingForApproval");
        long gate = waiting.path("stages").get(0).path("id").asLong();
        api.resumeStage(gate, false, "Rejected in Java SDK Lab");
        var done = LiveCoreTest.waitPipeline(api, id, running);
        assertEquals("Failed", done.path("status").asText());
        assertEquals(2, afterCalls.get());
        assertEquals("Failed", done.path("stages").get(0).path("status").asText());
      }
      worker.stop(Duration.ofSeconds(5));
      running.get(10, TimeUnit.SECONDS);
    }
  }

  private static void await(BooleanSupplier check) throws InterruptedException {
    long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(12);
    while (!check.getAsBoolean() && System.nanoTime() < until) Thread.sleep(20);
    assertTrue(check.getAsBoolean(), "Condition did not become true before deadline");
  }
}
