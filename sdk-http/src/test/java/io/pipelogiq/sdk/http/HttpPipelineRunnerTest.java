package io.pipelogiq.sdk.http;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import io.pipelogiq.sdk.core.Json;
import io.pipelogiq.sdk.core.PipelogiqOptions;
import io.pipelogiq.sdk.core.execution.*;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.Test;

class HttpPipelineRunnerTest {
  private static final String PRIVATE = "secret-api-key customer@example.invalid private-response-body";

  @Test
  void resultIsAcceptedBeforeAckAndProtocolHasSessionHeaders() throws Exception {
    try (Fixture server = new Fixture();
        HttpPipelineRunner worker = server.worker()) {
      worker.register(
          "work",
          Map.class,
          () ->
              (input, context) ->
                  StageResult.success("done").context("answer", input.get("value")));
      server.jobs.add(job(1, "work", 0));
      worker.start();
      worker.awaitReady(Duration.ofSeconds(5));
      await(() -> server.acks.size() == 1);
      assertTrue(server.events.indexOf("result") < server.events.indexOf("ack"));
      assertFalse(server.acks.get(0).path("requeue").asBoolean());
      assertEquals(1, server.results.size());
      assertTrue(server.results.get(0).path("isSuccess").asBoolean());
      await(() -> server.heartbeats.get() > 0);
      worker.stop(Duration.ofSeconds(1));
      assertTrue(server.shutdowns.get() > 0);
      assertTrue(server.sessionHeaders.get());
      assertEquals(1, worker.jobsProcessed());
      assertEquals("java", server.bootstrap.get().path("metadata").path("sdk").asText());
    }
  }

  @Test
  void duplicateLeaseIsAcknowledgedWithoutExecuting() throws Exception {
    try (Fixture server = new Fixture();
        HttpPipelineRunner worker = server.worker()) {
      server.acquireAllowed = false;
      AtomicInteger calls = new AtomicInteger();
      worker.register(
          "work",
          Void.class,
          () ->
              (input, ctx) -> {
                calls.incrementAndGet();
                return StageResult.success("bad");
              });
      server.jobs.add(job(2, "work", 0));
      worker.start();
      await(() -> server.acks.size() == 1);
      assertEquals(0, calls.get());
      assertTrue(server.results.isEmpty());
      assertFalse(server.acks.get(0).path("requeue").asBoolean());
    }
  }

  @Test
  void malformedJobIsDroppedAndWorkerKeepsPolling() throws Exception {
    try (Fixture server = new Fixture();
        HttpPipelineRunner worker = server.worker()) {
      worker.register("work", Void.class, () -> (input, ctx) -> StageResult.success("done"));
      server.jobs.add(Json.object().put("token", "bad").set("payload", Json.object()));
      server.jobs.add(job(3, "work", 0));
      worker.start();
      await(() -> server.acks.size() == 2);
      assertTrue(server.acks.stream().noneMatch(ack -> ack.path("requeue").asBoolean()));
      assertEquals(1, server.results.size());
    }
  }

  @Test
  void transientResultOutageRetriesSameResultAndDoesNotRepeatHandler() throws Exception {
    try (Diagnostics diagnostics = new Diagnostics();
        Fixture server = new Fixture();
        HttpPipelineRunner worker = server.worker()) {
      server.resultFailures.set(1);
      AtomicInteger calls = new AtomicInteger();
      worker.register(
          "work",
          Void.class,
          () ->
              (input, ctx) -> {
                calls.incrementAndGet();
                return StageResult.success("done");
              });
      server.jobs.add(job(4, "work", 0));
      worker.start();
      await(() -> server.acks.size() == 1);
      assertEquals(1, calls.get());
      assertEquals(2, server.results.size());
      assertEquals(server.results.get(0), server.results.get(1));
      assertFalse(server.acks.get(0).path("requeue").asBoolean());
      var failure = diagnostics.event("worker.result.failed");
      assertEquals("RESULT_REPORT_ERROR", failure.path("errorCode").asText());
      assertEquals(503, failure.path("httpStatus").asInt());
      assertEquals("exec-4", failure.path("executionId").asText());
      assertEquals(4, failure.path("stageId").asLong());
      assertEquals(server.results.get(0).path("traceId"), failure.path("traceId"));
      assertEquals(server.results.get(0).path("spanId"), failure.path("spanId"));
      assertFalse(diagnostics.entries.toString().contains(PRIVATE));
    }
  }

  @Test
  void acquireFailureIncludesIncomingTraceAndDoesNotExecuteHandler() throws Exception {
    try (Diagnostics diagnostics = new Diagnostics();
        Fixture server = new Fixture();
        HttpPipelineRunner worker = server.worker()) {
      server.acquireStatus = 503;
      AtomicInteger calls = new AtomicInteger();
      worker.register("work", Void.class, () -> (input, context) -> {
        calls.incrementAndGet();
        return StageResult.success("unused");
      });
      var job = job(44, "work", 0);
      ((ObjectNode) job.path("payload")).put("traceparent",
          "00-0123456789abcdef0123456789abcdef-0123456789abcdef-01");
      server.jobs.add(job);
      worker.start();
      await(() -> server.acks.size() == 1);
      assertEquals(0, calls.get());
      assertTrue(server.acks.get(0).path("requeue").asBoolean());
      var failure = diagnostics.event("worker.lease.acquire.failed");
      assertEquals(503, failure.path("httpStatus").asInt());
      assertEquals(1, failure.path("pipelineId").asLong());
      assertEquals(44, failure.path("stageId").asLong());
      assertEquals("exec-44", failure.path("executionId").asText());
      assertEquals("0123456789abcdef0123456789abcdef", failure.path("traceId").asText());
      assertFalse(failure.path("stackFrames").isEmpty());
      assertFalse(diagnostics.entries.toString().contains(PRIVATE));
    }
  }

  @Test
  void acknowledgementFailureRetainsCompletedStageTraceWithoutRepeatingHandler() throws Exception {
    try (Diagnostics diagnostics = new Diagnostics();
        Fixture server = new Fixture();
        HttpPipelineRunner worker = server.worker()) {
      server.ackStatus = 503;
      AtomicInteger calls = new AtomicInteger();
      worker.register("work", Void.class, () -> (input, context) -> {
        calls.incrementAndGet();
        return StageResult.success("done");
      });
      server.jobs.add(job(45, "work", 0));
      worker.start();
      await(() -> diagnostics.hasEvent("worker.ack.failed"));
      var failure = diagnostics.event("worker.ack.failed");
      assertEquals(1, calls.get());
      assertEquals(503, failure.path("httpStatus").asInt());
      assertEquals("exec-45", failure.path("executionId").asText());
      assertEquals(server.results.get(0).path("traceId"), failure.path("traceId"));
      assertFalse(diagnostics.entries.toString().contains(PRIVATE));
    }
  }

  @Test
  void permanentlyRejectedResultIsDropped() throws Exception {
    try (Fixture server = new Fixture();
        HttpPipelineRunner worker = server.worker()) {
      server.resultStatus = 400;
      worker.register("work", Void.class, () -> (input, ctx) -> StageResult.success("done"));
      server.jobs.add(job(5, "work", 0));
      worker.start();
      await(() -> server.acks.size() == 1);
      assertFalse(server.acks.get(0).path("requeue").asBoolean());
      assertEquals(1, server.results.size());
    }
  }

  @Test
  void lostLeaseCancelsHandlerAndSuppressesLateResult() throws Exception {
    try (Diagnostics diagnostics = new Diagnostics();
        Fixture server = new Fixture();
        HttpPipelineRunner worker = server.worker()) {
      server.renewAllowed = false;
      AtomicBoolean cancelled = new AtomicBoolean();
      worker.register(
          "work",
          Void.class,
          () ->
              (input, ctx) -> {
                while (!ctx.isCancelled()) {
                  try {
                    Thread.sleep(5);
                  } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                    break;
                  }
                }
                cancelled.set(true);
                return StageResult.success("late");
              });
      server.jobs.add(job(6, "work", 0));
      worker.start();
      await(() -> server.acks.size() == 1);
      await(cancelled::get);
      assertTrue(server.renewals.get() > 0);
      assertTrue(server.results.isEmpty());
      assertFalse(server.acks.get(0).path("requeue").asBoolean());
      var lost = diagnostics.event("worker.lease.lost");
      assertEquals("LEASE_NOT_RENEWED", lost.path("errorCode").asText());
      assertEquals("exec-6", lost.path("executionId").asText());
      assertEquals(32, lost.path("traceId").asText().length());
    }
  }

  @Test
  void timeoutDoesNotDisposeScopeUntilIgnoringHandlerActuallyFinishes() throws Exception {
    CountDownLatch release = new CountDownLatch(1);
    AtomicBoolean closed = new AtomicBoolean(), started = new AtomicBoolean();
    class Handler implements StageHandler<Void>, AutoCloseable {
      public StageResult execute(Void input, StageContext ctx) {
        started.set(true);
        while (release.getCount() > 0) {
          try {
            release.await();
          } catch (InterruptedException ignored) {
          }
        }
        return StageResult.success("late");
      }

      public void close() {
        closed.set(true);
      }
    }
    try (Fixture server = new Fixture();
        HttpPipelineRunner worker = server.worker()) {
      worker.register("work", Void.class, Handler::new);
      server.jobs.add(job(7, "work", 1));
      worker.start();
      await(started::get);
      await(() -> server.acks.size() == 1);
      assertFalse(closed.get());
      assertEquals("TIMEOUT", server.results.get(0).path("errorCode").asText());
      assertTrue(server.results.get(0).path("retryable").asBoolean());
      assertTrue(server.results.get(0).path("contextItems").isEmpty());
      release.countDown();
      await(closed::get);
      assertEquals(1, server.results.size());
    } finally {
      release.countDown();
    }
  }

  @Test
  void gracePeriodLetsActiveHandlerReportAndAck() throws Exception {
    CountDownLatch started = new CountDownLatch(1), release = new CountDownLatch(1);
    try (Fixture server = new Fixture();
        HttpPipelineRunner worker = server.worker()) {
      worker.register(
          "work",
          Void.class,
          () ->
              (input, ctx) -> {
                started.countDown();
                release.await();
                return StageResult.success("done");
              });
      server.jobs.add(job(8, "work", 0));
      worker.start();
      assertTrue(started.await(5, TimeUnit.SECONDS));
      CompletableFuture<Void> stopping =
          CompletableFuture.runAsync(() -> worker.stop(Duration.ofSeconds(2)));
      release.countDown();
      stopping.get(5, TimeUnit.SECONDS);
      assertEquals(1, server.results.size());
      assertEquals(1, server.acks.size());
      assertFalse(server.acks.get(0).path("requeue").asBoolean());
    } finally {
      release.countDown();
    }
  }

  @Test
  void drainDeadlineStopsIgnoringHandlerWithoutLatePublication() throws Exception {
    CountDownLatch started = new CountDownLatch(1), release = new CountDownLatch(1);
    AtomicBoolean closed = new AtomicBoolean();
    class Handler implements StageHandler<Void>, AutoCloseable {
      public StageResult execute(Void input, StageContext ctx) {
        started.countDown();
        while (release.getCount() > 0) {
          try {
            release.await();
          } catch (InterruptedException ignored) {
          }
        }
        return StageResult.success("late");
      }

      public void close() {
        closed.set(true);
      }
    }
    try (Fixture server = new Fixture();
        HttpPipelineRunner worker = server.worker()) {
      worker.register("work", Void.class, Handler::new);
      server.jobs.add(job(9, "work", 0));
      worker.start();
      assertTrue(started.await(5, TimeUnit.SECONDS));
      Instant before = Instant.now();
      worker.stop(Duration.ofMillis(50));
      assertTrue(Duration.between(before, Instant.now()).toSeconds() < 5);
      assertFalse(closed.get());
      release.countDown();
      await(closed::get);
      assertTrue(server.results.isEmpty());
    } finally {
      release.countDown();
    }
  }

  @Test
  void heartbeatSessionRejectionRebootstraps() throws Exception {
    try (Fixture server = new Fixture();
        HttpPipelineRunner worker = server.worker()) {
      server.rejectHeartbeat.set(true);
      worker.register("work", Void.class, () -> (input, ctx) -> StageResult.success("done"));
      worker.start();
      await(() -> server.bootstraps.get() >= 2);
      assertTrue(worker.isRunning());
    }
  }

  @org.junit.jupiter.params.ParameterizedTest
  @org.junit.jupiter.params.provider.ValueSource(ints = {400, 401, 403, 500})
  void bootstrapRejectionKeepsLifetimeAliveAndRecovers(int status) throws Exception {
    try (Fixture server = new Fixture();
        HttpPipelineRunner worker = server.worker()) {
      server.bootstrapStatus = status;
      worker.register("work", Void.class, () -> (input, ctx) -> StageResult.success("done"));
      var future = worker.start();
      await(() -> server.bootstrapFailures.get() >= 1);
      assertFalse(future.isDone());
      assertTrue(worker.isRunning());
      server.bootstrapStatus = 200;
      worker.awaitReady(Duration.ofSeconds(5));
      server.jobs.add(job(1, "work", 0));
      await(() -> server.results.size() == 1);
      assertTrue(server.results.get(0).path("isSuccess").asBoolean());
      worker.stop(Duration.ofSeconds(1));
      future.get(5, TimeUnit.SECONDS);
      worker.register("second", Void.class, () -> (input, ctx) -> StageResult.success("done"));
      assertFalse(worker.isRunning());
    }
  }

  @Test
  void runningWorkerSurvivesSessionLossAndRejectedRebootstrap() throws Exception {
    try (Fixture server = new Fixture(); HttpPipelineRunner worker = server.worker()) {
      worker.register("work", Void.class, () -> (input, ctx) -> StageResult.success("done"));
      var lifetime = worker.start();
      worker.awaitReady(Duration.ofSeconds(3));
      server.bootstrapStatus = 401;
      server.rejectHeartbeat.set(true);
      await(() -> server.bootstrapFailures.get() >= 1);
      assertFalse(lifetime.isDone());
      assertTrue(worker.isRunning());
      server.bootstrapStatus = 200;
      server.jobs.add(job(1, "work", 0));
      await(() -> server.results.size() == 1);
      assertFalse(lifetime.isDone());
    }
  }

  @Test
  void explicitStopInterruptsReconnectBackoff() throws Exception {
    try (Fixture server = new Fixture(); HttpPipelineRunner worker = server.worker()) {
      server.bootstrapStatus = 503;
      worker.register("work", Void.class, () -> (input, ctx) -> StageResult.success("done"));
      var lifetime = worker.start();
      await(() -> server.bootstrapFailures.get() >= 3);
      Instant before = Instant.now();
      worker.stop(Duration.ZERO);
      lifetime.get(1, TimeUnit.SECONDS);
      assertTrue(Duration.between(before, Instant.now()).toMillis() < 1500);
      assertFalse(worker.isRunning());
    }
  }

  @Test
  void queueAuthorizationRejectionReconnectsWithoutEndingLifetime() throws Exception {
    try (Fixture server = new Fixture(); HttpPipelineRunner worker = server.worker()) {
      server.pullRejections.set(1);
      worker.register("work", Void.class, () -> (input, ctx) -> StageResult.success("done"));
      server.jobs.add(job(1, "work", 0));
      var lifetime = worker.start();
      await(() -> server.bootstraps.get() >= 2 && server.results.size() == 1);
      assertFalse(lifetime.isDone());
      assertTrue(worker.isRunning());
    }
  }

  @Test
  void stopCanRestartButCloseIsFinalAndConcurrentStartIsRejected() throws Exception {
    try (Fixture server = new Fixture();
        HttpPipelineRunner worker = server.worker()) {
      worker.register("work", Void.class, () -> (input, ctx) -> StageResult.success("done"));
      worker.start();
      worker.awaitReady(Duration.ofSeconds(3));
      assertThrows(IllegalStateException.class, worker::start);
      worker.stop(Duration.ofSeconds(1));
      worker.start();
      worker.awaitReady(Duration.ofSeconds(3));
      assertTrue(worker.isRunning());
      worker.close();
      worker.close();
      assertThrows(IllegalStateException.class, worker::start);
    }
  }

  @Test
  void deliveryConcurrencyNeverExceedsConfiguredBound() throws Exception {
    try (Fixture server = new Fixture();
        HttpPipelineRunner worker = server.worker()) {
      AtomicInteger active = new AtomicInteger(), max = new AtomicInteger();
      AtomicInteger finished = new AtomicInteger();
      for (String handler : List.of("a", "b", "c"))
        worker.register(
            handler,
            Void.class,
            () ->
                (input, ctx) -> {
                  int now = active.incrementAndGet();
                  max.accumulateAndGet(now, Math::max);
                  try {
                    Thread.sleep(120);
                    finished.incrementAndGet();
                    return StageResult.success("done");
                  } finally {
                    active.decrementAndGet();
                  }
                });
      for (int i = 0; i < 6; i++)
        server.jobs.add(job(20 + i, List.of("a", "b", "c").get(i % 3), 0));
      worker.start();
      await(() -> server.acks.size() == 6);
      assertTrue(max.get() <= 2);
      assertEquals(6, finished.get());
    }
  }

  @Test
  void idleLongPollCannotStarveAnotherQueueWhenConcurrencyIsOne() throws Exception {
    try (Fixture server = new Fixture();
        HttpPipelineRunner worker = server.worker(1)) {
      server.slowIdleQueue = true;
      CountDownLatch processed = new CountDownLatch(1);
      worker.register("idle", Void.class, () -> (input, ctx) -> StageResult.success("unused"));
      worker.register(
          "work",
          Void.class,
          () ->
              (input, ctx) -> {
                processed.countDown();
                return StageResult.success("done");
              });
      server.jobs.add(job(40, "work", 0));
      worker.start();
      worker.awaitReady(Duration.ofSeconds(3));
      assertTrue(processed.await(1, TimeUnit.SECONDS), "Idle queue held execution capacity");
      await(() -> server.acks.size() == 1);
    }
  }

  private static ObjectNode job(int id, String handler, int timeout) {
    ObjectNode payload =
        Json.object()
            .put("pipelineId", 1)
            .put("stageId", id)
            .put("executionId", "exec-" + id)
            .put("attempt", 1)
            .put("stageHandlerName", handler)
            .put("input", "{\"value\":42}")
            .put("timeoutSeconds", timeout);
    return Json.object().put("token", "token-" + id).set("payload", payload);
  }

  private static void await(BooleanSupplier check) throws InterruptedException {
    long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(8);
    while (!check.getAsBoolean() && System.nanoTime() < until) Thread.sleep(10);
    assertTrue(check.getAsBoolean(), "Condition did not become true before deadline");
  }

  private static final class Fixture implements AutoCloseable {
    final HttpServer server;
    final ExecutorService executor = Executors.newCachedThreadPool();
    final BlockingQueue<ObjectNode> jobs = new LinkedBlockingQueue<>();
    final List<JsonNode> results = new CopyOnWriteArrayList<>(),
        acks = new CopyOnWriteArrayList<>();
    final List<String> events = new CopyOnWriteArrayList<>();
    final AtomicInteger bootstraps = new AtomicInteger(),
        bootstrapFailures = new AtomicInteger(),
        pullRejections = new AtomicInteger(),
        heartbeats = new AtomicInteger(),
        renewals = new AtomicInteger(),
        shutdowns = new AtomicInteger(),
        resultFailures = new AtomicInteger();
    final AtomicBoolean sessionHeaders = new AtomicBoolean(true),
        rejectHeartbeat = new AtomicBoolean();
    final AtomicReference<JsonNode> bootstrap = new AtomicReference<>();
    volatile boolean acquireAllowed = true, renewAllowed = true, slowIdleQueue;
    volatile int resultStatus = 200, bootstrapStatus = 200, acquireStatus = 200, ackStatus = 200;

    Fixture() throws IOException {
      server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
      server.setExecutor(executor);
      server.createContext("/", this::handle);
      server.start();
    }

    HttpPipelineRunner worker() {
      return worker(2);
    }

    HttpPipelineRunner worker(int concurrency) {
      return new HttpPipelineRunner(
          PipelogiqOptions.builder()
              .apiUrl("http://127.0.0.1:" + server.getAddress().getPort())
              .apiKey("test-api-key")
              .workerName("test-worker")
              .heartbeatInterval(Duration.ofMillis(100))
              .leaseRenewInterval(Duration.ofMillis(100))
              .drainGracePeriod(Duration.ofMillis(500))
              .maxConcurrency(concurrency)
              .build());
    }

    void handle(HttpExchange request) throws IOException {
      String path = request.getRequestURI().getPath();
      try {
        String raw = new String(request.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
        JsonNode body = raw.isBlank() ? Json.object() : Json.read(raw, JsonNode.class);
        if ((path.equals("/jobs/pull") || path.endsWith("/result"))
            && request.getRequestHeaders().getFirst("Authorization") != null) {
          send(request, 401, Json.object());
          return;
        }
        if (!path.equals("/workers/bootstrap") && !path.equals("/jobs/ack"))
          if (request.getRequestHeaders().getFirst("X-Worker-Session") == null)
            sessionHeaders.set(false);
        if (path.equals("/workers/bootstrap")) {
          bootstrap.set(body);
          int serial = bootstraps.incrementAndGet();
          ObjectNode response =
              Json.object()
                  .put("workerId", "worker")
                  .put("workerSessionToken", "session-" + serial);
          response.set("application", Json.object().put("appId", "app"));
          response.set("queues", Json.object().put("stageNextPattern", "test.{appId}.{handler}"));
          int status = bootstrapStatus;
          if (status != 200) bootstrapFailures.incrementAndGet();
          send(request, status, response);
        } else if (path.equals("/jobs/pull")) {
          if (pullRejections.getAndUpdate(value -> Math.max(0, value - 1)) > 0) {
            send(request, 403, Json.object());
            return;
          }
          if (slowIdleQueue && body.path("queue").asText().endsWith(".idle")) {
            Thread.sleep(2000);
            send(request, 204, null);
          } else {
            ObjectNode job = jobs.poll(30, TimeUnit.MILLISECONDS);
            send(request, job == null ? 204 : 200, job);
          }
        } else if (path.endsWith("/lease/acquire")) send(request, acquireStatus,
            lease(acquireAllowed).put("private", PRIVATE));
        else if (path.endsWith("/lease/renew")) {
          renewals.incrementAndGet();
          send(request, 200, lease(renewAllowed));
        } else if (path.endsWith("/result")) {
          results.add(body);
          events.add("result");
          send(
              request,
              resultFailures.getAndUpdate(v -> Math.max(0, v - 1)) > 0 ? 503 : resultStatus,
              Json.object().put("accepted", true).put("private", PRIVATE));
        } else if (path.equals("/jobs/ack")) {
          acks.add(body);
          events.add("ack");
          send(request, ackStatus, Json.object().put("private", PRIVATE));
        } else if (path.equals("/workers/heartbeat")) {
          heartbeats.incrementAndGet();
          send(request, rejectHeartbeat.compareAndSet(true, false) ? 401 : 200, Json.object());
        } else if (path.equals("/workers/shutdown")) {
          shutdowns.incrementAndGet();
          send(request, 200, Json.object());
        } else if (path.equals("/workers/events")) send(request, 200, Json.object());
        else send(request, 404, Json.object());
      } catch (InterruptedException ex) {
        Thread.currentThread().interrupt();
        send(request, 503, Json.object());
      } finally {
        request.close();
      }
    }

    ObjectNode lease(boolean acquired) {
      return Json.object()
          .put("acquired", acquired)
          .put("attempt", 1)
          .put("leaseExpiresAt", Instant.now().plusSeconds(4).toString());
    }

    void send(HttpExchange request, int status, Object body) throws IOException {
      byte[] bytes = body == null ? new byte[0] : Json.write(body).getBytes(StandardCharsets.UTF_8);
      request.getResponseHeaders().set("Content-Type", "application/json");
      request.sendResponseHeaders(status, status == 204 ? -1 : bytes.length);
      if (status != 204) request.getResponseBody().write(bytes);
    }

    public void close() {
      server.stop(0);
      executor.shutdownNow();
    }
  }

  private static final class Diagnostics extends java.util.logging.Handler implements AutoCloseable {
    final List<JsonNode> entries = new CopyOnWriteArrayList<>();
    final java.util.logging.Logger logger = java.util.logging.Logger.getLogger("io.pipelogiq.sdk.diagnostics");
    Diagnostics() { logger.addHandler(this); }
    public void publish(java.util.logging.LogRecord record) { entries.add(Json.parse(record.getMessage())); }
    public void flush() {}
    public void close() { logger.removeHandler(this); }
    boolean hasEvent(String name) { return entries.stream().anyMatch(e -> name.equals(e.path("event").asText())); }
    JsonNode event(String name) { return entries.stream().filter(e -> name.equals(e.path("event").asText()))
        .findFirst().orElseThrow(() -> new AssertionError("Missing diagnostic " + name)); }
  }
}
