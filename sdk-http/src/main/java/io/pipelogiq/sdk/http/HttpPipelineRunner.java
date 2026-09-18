package io.pipelogiq.sdk.http;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.pipelogiq.sdk.core.Json;
import io.pipelogiq.sdk.core.PipelogiqOptions;
import io.pipelogiq.sdk.core.api.ApiException;
import io.pipelogiq.sdk.core.api.PipelogiqApiClient;
import io.pipelogiq.sdk.core.execution.AbstractWorkerRunner;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;

/** HTTP-only worker: long polling, execution leases, result-before-ACK delivery. */
public final class HttpPipelineRunner extends AbstractWorkerRunner {
  private final List<Thread> pumps = new CopyOnWriteArrayList<>();
  private final Set<CompletableFuture<JsonNode>> pulls = ConcurrentHashMap.newKeySet();

  public HttpPipelineRunner(PipelogiqOptions options) {
    super(options);
  }

  public HttpPipelineRunner(PipelogiqOptions options, PipelogiqApiClient api) {
    super(options, api);
  }

  @Override
  protected void runTransport(Session session) throws Exception {
    List<String> queues = stageQueues(session);
    Semaphore capacity = new Semaphore(options.maxConcurrency());
    CompletableFuture<Throwable> fatal = new CompletableFuture<>();
    for (String queue : queues) {
      Thread pump =
          daemonFactory("pipelogiq-http-pull")
              .newThread(() -> poll(session, queue, capacity, fatal));
      pumps.add(pump);
      pump.start();
    }
    markReady(session);
    while (intakeActive(session) && !fatal.isDone()) Thread.sleep(100);
    stopIntake();
    if (fatal.isDone()) {
      Throwable cause = fatal.join();
      if (cause instanceof ConfigurationException configuration) throw configuration;
      throw new IllegalStateException("HTTP queue pump failed.", cause);
    }
  }

  private void poll(
      Session session, String queue, Semaphore capacity, CompletableFuture<Throwable> fatal) {
    long backoff = 100;
    while (intakeActive(session)) {
      boolean acquired = false;
      try {
        // Idle queues must not hold execution capacity: otherwise an idle
        // handler can starve a populated queue for the entire long poll.
        CompletableFuture<JsonNode> pull =
            api.requestAsync(
                "POST",
                "/jobs/pull",
                Json.object().put("queue", queue).put("waitSeconds", 20),
                options.apiTimeout().plusSeconds(20),
                session.headers());
        pulls.add(pull);
        if (!intakeActive(session)) pull.cancel(true);
        JsonNode job;
        try {
          job = pull.get();
        } catch (ExecutionException ex) {
          if (ex.getCause() instanceof RuntimeException error) throw error;
          throw new CompletionException(ex.getCause());
        } finally {
          pulls.remove(pull);
        }
        backoff = 100;
        if (job == null || job.isNull() || job.isMissingNode()) continue;
        String token = job.path("token").asText();
        if (token.isBlank()) {
          event(
              session,
              "WARN",
              "worker.job_payload_invalid",
              "Gateway returned a delivery without an acknowledgement token.");
          continue;
        }
        while (intakeActive(session)
            && !(acquired = capacity.tryAcquire(100, TimeUnit.MILLISECONDS))) {}
        if (!intakeActive(session)) {
          ack(token, true);
          continue;
        }
        deliver(
            session,
            job.get("payload"),
            requeue -> {
              try {
                ack(token, requeue);
              } finally {
                capacity.release();
              }
            });
        acquired = false;
      } catch (InterruptedException ex) {
        Thread.currentThread().interrupt();
        return;
      } catch (ApiException ex) {
        if (ex.statusCode() == 401) {
          invalidate(session);
          return;
        }
        if (ex.statusCode() == 403) {
          fatal.complete(
              new ConfigurationException(
                  "Worker queue is not authorized for this application.", ex));
          invalidate(session);
          return;
        }
        pause(Duration.ofMillis(ex.statusCode() == 429 ? 1000 : backoff));
        backoff = Math.min(5000, backoff * 2);
      } catch (RuntimeException ex) {
        if (intakeActive(session)) {
          pause(Duration.ofMillis(backoff));
          backoff = Math.min(5000, backoff * 2);
        }
      } finally {
        if (acquired) capacity.release();
      }
    }
  }

  private void ack(String token, boolean requeue) {
    try {
      api.request(
          "POST",
          "/jobs/ack",
          Json.object().put("token", token).put("requeue", requeue),
          Duration.ofSeconds(5));
    } catch (ApiException ex) {
      if (ex.statusCode() != 404 && ex.statusCode() != 410) throw ex;
    }
  }

  @Override
  protected boolean publishResult(Session session, ObjectNode result, Duration remaining) {
    JsonNode response =
        sessionRequest(
            session, "/stages/" + result.path("stageId").asLong() + "/result", result, remaining);
    return response.path("accepted").asBoolean(false);
  }

  @Override
  protected void stopIntake() {
    for (CompletableFuture<JsonNode> pull : pulls) pull.cancel(true);
  }

  @Override
  protected void closeTransport() {
    for (Thread pump : pumps) {
      try {
        pump.join(100);
      } catch (InterruptedException ex) {
        Thread.currentThread().interrupt();
      }
    }
    pumps.removeIf(thread -> !thread.isAlive());
  }
}
