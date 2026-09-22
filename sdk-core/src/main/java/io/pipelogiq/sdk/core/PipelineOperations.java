package io.pipelogiq.sdk.core;

import io.pipelogiq.sdk.core.api.PipelogiqApiClient;
import io.pipelogiq.sdk.core.client.*;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.*;

/** Typed pipeline lookup, cancellation, dynamic stages and bounded completion waits. */
public final class PipelineOperations {
  private final PipelogiqClient client;

  PipelineOperations(PipelogiqClient client) {
    this.client = client;
  }

  public PipelineDraft create(String name) {
    return client.pipeline(name);
  }

  public PipelineResponse get(long id) {
    return PipelogiqApiClient.await(getAsync(id));
  }

  public CompletableFuture<PipelineResponse> getAsync(long id) {
    return client.execute(() -> client.api().getPipelineAsync(id), PipelineResponse::new);
  }

  public PipelineResponse getByIdempotencyKey(String key) {
    return PipelogiqApiClient.await(getByIdempotencyKeyAsync(key));
  }

  public CompletableFuture<PipelineResponse> getByIdempotencyKeyAsync(String key) {
    return client.execute(
        () -> client.api().getPipelineByIdempotencyKeyAsync(key), PipelineResponse::new);
  }

  public void cancel(long id) {
    PipelogiqApiClient.await(cancelAsync(id));
  }

  public CompletableFuture<Void> cancelAsync(long id) {
    return client.execute(() -> client.api().cancelPipelineAsync(id), ignored -> null);
  }

  public AppendStagesResponse append(long id, StageDefinition... stages) {
    return append(id, Arrays.asList(stages));
  }

  public AppendStagesResponse append(long id, List<StageDefinition> stages) {
    return PipelogiqApiClient.await(appendAsync(id, stages));
  }

  public CompletableFuture<AppendStagesResponse> appendAsync(long id, StageDefinition... stages) {
    return appendAsync(id, Arrays.asList(stages));
  }

  public CompletableFuture<AppendStagesResponse> appendAsync(
      long id, List<StageDefinition> stages) {
    var definitions = List.copyOf(stages).stream().map(StageDefinition::toJson).toList();
    if (definitions.isEmpty()) throw new IllegalArgumentException("At least one stage is required");
    return client.execute(
        () -> client.api().appendStagesAsync(id, definitions), AppendStagesResponse::new);
  }

  /** Waits locally; timeout and thread interruption never cancel the durable server pipeline. */
  public PipelineResponse waitForCompletion(long id, Duration timeout) {
    return PipelogiqApiClient.await(waitForCompletionAsync(id, timeout));
  }

  public PipelineResponse waitForCompletion(long id, Duration timeout, Duration pollInterval) {
    return PipelogiqApiClient.await(waitForCompletionAsync(id, timeout, pollInterval));
  }

  public CompletableFuture<PipelineResponse> waitForCompletionAsync(long id, Duration timeout) {
    return waitForCompletionAsync(id, timeout, Duration.ofMillis(250));
  }

  /** Cancelling the returned future stops polling and cancels the current HTTP request. */
  public CompletableFuture<PipelineResponse> waitForCompletionAsync(
      long id, Duration timeout, Duration pollInterval) {
    client.ensureOpen();
    if (id <= 0) throw new IllegalArgumentException("Pipeline ID must be positive");
    long timeoutNanos = positiveNanos(timeout, "timeout");
    long pollNanos = positiveNanos(pollInterval, "pollInterval");
    return new CompletionWait(id, timeout, timeoutNanos, pollNanos).start();
  }

  private static long positiveNanos(Duration value, String name) {
    Objects.requireNonNull(value, name);
    if (value.isNegative() || value.isZero())
      throw new IllegalArgumentException(name + " must be positive");
    try {
      return value.toNanos();
    } catch (ArithmeticException error) {
      throw new IllegalArgumentException(name + " is too large", error);
    }
  }

  private final class CompletionWait {
    private final long id, deadline, pollNanos, timeoutNanos;
    private final Duration timeout;
    private final CompletableFuture<PipelineResponse> result;
    private CompletableFuture<PipelineResponse> current;
    private ScheduledFuture<?> next, expiry;
    private boolean finishing;

    CompletionWait(long id, Duration timeout, long timeoutNanos, long pollNanos) {
      this.id = id;
      this.timeout = timeout;
      this.timeoutNanos = timeoutNanos;
      this.pollNanos = pollNanos;
      deadline = System.nanoTime() + timeoutNanos;
      result = client.track(new CompletableFuture<>());
      result.whenComplete((value, error) -> cleanup());
    }

    synchronized CompletableFuture<PipelineResponse> start() {
      if (result.isDone()) return result;
      try {
        expiry = client.timer().schedule(this::timedOut, timeoutNanos, TimeUnit.NANOSECONDS);
        poll();
      } catch (RuntimeException error) {
        result.completeExceptionally(error);
      }
      return result;
    }

    private synchronized void poll() {
      if (result.isDone()) return;
      long remaining = deadline - System.nanoTime();
      if (remaining <= 0) {
        timedOut();
        return;
      }
      try {
        Duration requestTimeout = Duration.ofNanos(remaining);
        if (requestTimeout.compareTo(client.api().options().apiTimeout()) > 0)
          requestTimeout = client.api().options().apiTimeout();
        Duration bounded = requestTimeout;
        current =
            client.execute(() -> client.api().getPipelineAsync(id, bounded), PipelineResponse::new);
        current.whenComplete(this::received);
      } catch (RuntimeException error) {
        result.completeExceptionally(error);
      }
    }

    private synchronized void received(PipelineResponse pipeline, Throwable error) {
      current = null;
      if (result.isDone() || finishing) return;
      if (deadline - System.nanoTime() <= 0) {
        timedOut();
        return;
      }
      if (error != null) {
        result.completeExceptionally(error);
        return;
      }
      try {
        if (pipeline.isTerminal()) {
          result.complete(pipeline);
          return;
        }
        next =
            client
                .timer()
                .schedule(
                    this::poll,
                    Math.min(pollNanos, deadline - System.nanoTime()),
                    TimeUnit.NANOSECONDS);
      } catch (RuntimeException invalidResponseOrRejected) {
        result.completeExceptionally(invalidResponseOrRejected);
      }
    }

    private synchronized void timedOut() {
      if (result.isDone()) return;
      finishing = true;
      cleanup();
      result.completeExceptionally(new PipelineWaitTimeoutException(id, timeout));
    }

    private synchronized void cleanup() {
      if (expiry != null) expiry.cancel(false);
      if (next != null) next.cancel(false);
      if (current != null) current.cancel(true);
    }
  }
}
