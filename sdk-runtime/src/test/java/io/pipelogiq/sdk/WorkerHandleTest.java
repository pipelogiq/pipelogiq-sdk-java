package io.pipelogiq.sdk;

import static org.junit.jupiter.api.Assertions.*;

import io.pipelogiq.sdk.core.PipelogiqOptions;
import io.pipelogiq.sdk.core.api.PipelogiqApiClient;
import io.pipelogiq.sdk.core.execution.HandlerRegistry;
import io.pipelogiq.sdk.core.execution.WorkerRunner;
import java.time.Duration;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class WorkerHandleTest {
  @Test
  void duplicateStartDoesNotCloseTheRunningWorker() {
    var runner = new FakeRunner(false);
    try (var api = api();
        var worker = new WorkerHandle(runner, api, false, Duration.ofSeconds(2))) {
      worker.start();
      assertThrows(IllegalStateException.class, worker::start);
      assertTrue(worker.isRunning());
      assertEquals(1, runner.starts.get());
      assertEquals(0, runner.closes.get());
    }
    assertEquals(1, runner.closes.get());
  }

  @Test
  void concurrentStartDoesNotCancelFirstStartup() throws Exception {
    var runner = new FakeRunner(true);
    try (var api = api();
        var worker = new WorkerHandle(runner, api, false, Duration.ofSeconds(2))) {
      var first = CompletableFuture.supplyAsync(worker::start);
      try {
        assertTrue(runner.awaiting.await(2, TimeUnit.SECONDS));
        assertThrows(IllegalStateException.class, worker::start);
        assertEquals(0, runner.closes.get());
        runner.ready.countDown();
        assertSame(worker, first.get(2, TimeUnit.SECONDS));
        assertTrue(worker.isRunning());
      } finally {
        runner.ready.countDown();
      }
    }
  }

  @Test
  void closeDisposesFacadeEvenWhenRunnerCleanupFails() {
    var runner = new FakeRunner(false);
    runner.closeFailure = new IllegalStateException("runner cleanup");
    try (var api = api()) {
      var worker = new WorkerHandle(runner, api, false, Duration.ofSeconds(2));
      var client = worker.client();
      worker.start();
      assertSame(runner.closeFailure, assertThrows(IllegalStateException.class, worker::close));
      assertThrows(IllegalStateException.class, () -> client.pipeline("already closed"));
      worker.close();
      assertEquals(1, runner.closes.get());
    }
  }

  @Test
  void startupFailureRetainsCleanupFailureAsSuppressed() {
    var runner = new FakeRunner(false);
    runner.startFailure = new IllegalStateException("startup");
    runner.closeFailure = new IllegalStateException("cleanup");
    try (var api = api()) {
      var worker = new WorkerHandle(runner, api, false, Duration.ofSeconds(2));
      var failure = assertThrows(IllegalStateException.class, worker::start);
      assertSame(runner.startFailure, failure);
      assertArrayEquals(new Throwable[] {runner.closeFailure}, failure.getSuppressed());
      assertThrows(IllegalStateException.class, () -> worker.client().pipeline("closed"));
      assertEquals(1, runner.closes.get());
    }
  }

  private static PipelogiqApiClient api() {
    return new PipelogiqApiClient(PipelogiqOptions.builder().apiKey("fixture").build());
  }

  private static final class FakeRunner implements WorkerRunner {
    private final HandlerRegistry registry = new HandlerRegistry();
    private final CompletableFuture<Void> lifetime = new CompletableFuture<>();
    final CountDownLatch ready;
    final CountDownLatch awaiting = new CountDownLatch(1);
    final AtomicInteger starts = new AtomicInteger();
    final AtomicInteger closes = new AtomicInteger();
    RuntimeException startFailure;
    RuntimeException closeFailure;

    FakeRunner(boolean awaitReadiness) {
      ready = new CountDownLatch(awaitReadiness ? 1 : 0);
    }

    public HandlerRegistry registry() {
      return registry;
    }

    public CompletableFuture<Void> start() {
      starts.incrementAndGet();
      if (startFailure != null) throw startFailure;
      return lifetime;
    }

    public void awaitReady(Duration timeout) {
      awaiting.countDown();
      try {
        if (!ready.await(timeout.toMillis(), TimeUnit.MILLISECONDS))
          throw new IllegalStateException("Readiness timeout");
      } catch (InterruptedException error) {
        Thread.currentThread().interrupt();
        throw new IllegalStateException(error);
      }
    }

    public void stop(Duration gracePeriod) {
      close();
    }

    public void close() {
      closes.incrementAndGet();
      ready.countDown();
      lifetime.complete(null);
      if (closeFailure != null) throw closeFailure;
    }
  }
}
