package io.pipelogiq.sdk;

import static org.junit.jupiter.api.Assertions.*;

import com.sun.net.httpserver.HttpServer;
import io.pipelogiq.sdk.core.Json;
import io.pipelogiq.sdk.core.api.PipelogiqApiClient;
import io.pipelogiq.sdk.core.execution.*;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class WorkerFacadeTest {
  @Stage("orders.record")
  public static class RecordOrder implements NoInputStageHandler {
    public StageResult execute(StageContext context) {
      return StageResult.success("Recorded");
    }
  }

  @Test
  void sameRegistrationUsesConfiguredTransportWithoutConnecting() {
    for (String transport : new String[] {"http", "amqp"}) {
      var config =
          PipelogiqConfig.from(Map.of("api-key", "fixture", "transport", transport), Map.of());
      try (var worker = Pipelogiq.worker().config(config).stages(RecordOrder.class).build()) {
        assertEquals(java.util.Set.of("orders.record"), worker.runner().registry().names());
        assertEquals(
            transport.equals("http") ? "HttpPipelineRunner" : "AmqpPipelineRunner",
            worker.runner().getClass().getSimpleName());
      }
    }
  }

  @Test
  void startReturnsReadyWorkerAndCloseNotifiesServer() throws Exception {
    try (var server = new ControlPlane()) {
      var worker = Pipelogiq.worker().config(server.config()).stages(RecordOrder.class).start();
      assertTrue(worker.isRunning());
      assertTrue(server.heartbeats.get() > 0);
      assertNotNull(worker.client());
      worker.close();
      worker.close();
      assertFalse(worker.isRunning());
      assertTrue(worker.completion().isDone());
      assertEquals(1, server.shutdowns.get());
    }
  }

  @Test
  void missingStagesAndDuplicateRegistrationsFailBeforeBootstrap() throws Exception {
    try (var server = new ControlPlane()) {
      assertThrows(
          IllegalArgumentException.class, () -> Pipelogiq.worker().config(server.config()).build());
      assertThrows(
          IllegalArgumentException.class,
          () ->
              Pipelogiq.worker()
                  .config(server.config())
                  .stages(RecordOrder.class, RecordOrder.class)
                  .build());
      assertEquals(0, server.bootstraps.get());
    }
  }

  @Test
  void suppliedClientSurvivesWorkerClose() throws Exception {
    try (var server = new ControlPlane();
        var api = new PipelogiqApiClient(server.config().options())) {
      try (var worker =
          Pipelogiq.worker()
              .config(server.config())
              .apiClient(api)
              .stages(RecordOrder.class)
              .start()) {
        assertTrue(worker.isRunning());
      }
      assertEquals("ok", api.request("GET", "/health", null).path("status").asText());
    }
  }

  @Test
  void bootstrapRejectionIsReportedAndResourcesClose() throws Exception {
    try (var server = new ControlPlane()) {
      server.bootstrapStatus = 401;
      var worker = Pipelogiq.worker().config(server.config()).stages(RecordOrder.class).build();
      assertThrows(IllegalStateException.class, worker::start);
      assertFalse(worker.isRunning());
      worker.close();
    }
  }

  @Test
  void standaloneEntrypointHandlesTerminationWithoutUserShutdownCode() throws Exception {
    try (var server = new ControlPlane()) {
      String javaExecutable =
          java.nio.file.Path.of(System.getProperty("java.home"), "bin", "java").toString();
      Process process =
          new ProcessBuilder(
                  javaExecutable,
                  "-cp",
                  System.getProperty("java.class.path"),
                  Standalone.class.getName(),
                  server.url())
              .redirectErrorStream(true)
              .redirectOutput(ProcessBuilder.Redirect.DISCARD)
              .start();
      try {
        long deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos();
        while (server.heartbeats.get() == 0 && process.isAlive() && System.nanoTime() < deadline)
          Thread.sleep(20);
        assertTrue(server.heartbeats.get() > 0, "Child worker must report readiness");
        process.destroy();
        assertTrue(process.waitFor(10, TimeUnit.SECONDS), "Graceful termination must finish");
        assertEquals(1, server.shutdowns.get());
      } finally {
        if (process.isAlive()) process.destroyForcibly().waitFor();
      }
    }
  }

  public static class Standalone {
    public static void main(String[] args) {
      Pipelogiq.worker()
          .config(
              PipelogiqConfig.from(
                  Map.of("api-url", args[0], "api-key", "fixture", "drain-grace-period", "100ms"),
                  Map.of()))
          .stages(RecordOrder.class)
          .run();
    }
  }

  static class ControlPlane implements AutoCloseable {
    final HttpServer server;
    final ExecutorService executor = Executors.newCachedThreadPool();
    final AtomicInteger heartbeats = new AtomicInteger(),
        shutdowns = new AtomicInteger(),
        bootstraps = new AtomicInteger();
    volatile int bootstrapStatus = 200;

    ControlPlane() throws Exception {
      server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
      server.setExecutor(executor);
      server.createContext(
          "/",
          request -> {
            request.getRequestBody().readAllBytes();
            String path = request.getRequestURI().getPath();
            int status = 200;
            Object response = Map.of();
            if (path.equals("/workers/bootstrap")) {
              bootstraps.incrementAndGet();
              status = bootstrapStatus;
              response =
                  Map.of(
                      "workerId",
                      "fixture-worker",
                      "workerSessionToken",
                      "fixture-session",
                      "application",
                      Map.of("appId", "fixture-app"),
                      "queues",
                      Map.of("stageNextPattern", "test.{appId}.{handler}"));
            } else if (path.equals("/workers/heartbeat")) heartbeats.incrementAndGet();
            else if (path.equals("/workers/shutdown")) shutdowns.incrementAndGet();
            else if (path.equals("/jobs/pull")) {
              try {
                Thread.sleep(25);
              } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
              }
              status = 204;
            } else if (path.equals("/health")) response = Map.of("status", "ok");
            byte[] bytes = Json.write(response).getBytes(StandardCharsets.UTF_8);
            request.getResponseHeaders().set("Content-Type", "application/json");
            request.sendResponseHeaders(status, status == 204 ? -1 : bytes.length);
            if (status != 204) request.getResponseBody().write(bytes);
            request.close();
          });
      server.start();
    }

    String url() {
      return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    PipelogiqConfig config() {
      return PipelogiqConfig.from(
          Map.of(
              "api-url",
              url(),
              "api-key",
              "fixture",
              "startup-timeout",
              "2s",
              "drain-grace-period",
              "100ms"),
          Map.of());
    }

    public void close() {
      server.stop(0);
      executor.shutdownNow();
    }
  }
}
