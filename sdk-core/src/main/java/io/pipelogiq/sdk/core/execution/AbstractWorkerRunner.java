package io.pipelogiq.sdk.core.execution;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.pipelogiq.sdk.core.Json;
import io.pipelogiq.sdk.core.PipelogiqClient;
import io.pipelogiq.sdk.core.PipelogiqOptions;
import io.pipelogiq.sdk.core.api.ApiException;
import io.pipelogiq.sdk.core.api.PipelogiqApiClient;
import java.net.InetAddress;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;

/** Shared lease fencing, cancellation, invocation lifecycle and control plane protocol. */
public abstract class AbstractWorkerRunner implements WorkerRunner {
  protected final PipelogiqOptions options;
  protected final PipelogiqApiClient api;
  private final boolean ownsApi;
  private final PipelogiqClient handlerClient;
  private final HandlerRegistry registry;
  protected volatile boolean stopping;
  protected volatile Session currentSession;
  private final AtomicBoolean running = new AtomicBoolean();
  private final AtomicBoolean closed = new AtomicBoolean();
  private volatile CompletableFuture<Void> lifetime = CompletableFuture.completedFuture(null);
  private volatile CompletableFuture<Void> ready = new CompletableFuture<>();
  private ExecutorService dispatchers;
  private ExecutorService handlers;
  private ScheduledExecutorService monitors;
  private final Set<StageContext> executing = ConcurrentHashMap.newKeySet();
  private final AtomicInteger inFlight = new AtomicInteger();
  private final AtomicLong processed = new AtomicLong(), failed = new AtomicLong();
  private final Instant started = Instant.now();
  private final Object drainSignal = new Object();
  private long lastCpuNanos =
      ProcessHandle.current().info().totalCpuDuration().orElse(Duration.ZERO).toNanos();
  private long lastCpuSample = System.nanoTime();
  protected final System.Logger logger = System.getLogger(getClass().getName());

  protected AbstractWorkerRunner(PipelogiqOptions options) {
    this(options, new PipelogiqApiClient(options), true);
  }

  protected AbstractWorkerRunner(PipelogiqOptions options, PipelogiqApiClient api) {
    this(options, api, false);
  }

  private AbstractWorkerRunner(PipelogiqOptions options, PipelogiqApiClient api, boolean ownsApi) {
    this.options = Objects.requireNonNull(options);
    this.api = Objects.requireNonNull(api);
    this.ownsApi = ownsApi;
    this.handlerClient = new PipelogiqClient(api);
    this.registry = new HandlerRegistry(handlerClient);
  }

  public final HandlerRegistry registry() {
    return registry;
  }

  public final int inFlightJobs() {
    return inFlight.get();
  }

  public final long jobsProcessed() {
    return processed.get();
  }

  public final long jobsFailed() {
    return failed.get();
  }

  public final boolean isRunning() {
    return running.get();
  }

  @Override
  public synchronized CompletableFuture<Void> start() {
    if (closed.get()) throw new IllegalStateException("Worker is closed.");
    if (!running.compareAndSet(false, true))
      throw new IllegalStateException("Worker already running.");
    try {
      registry.freeze();
    } catch (RuntimeException ex) {
      running.set(false);
      throw ex;
    }
    stopping = false;
    ready = new CompletableFuture<>();
    dispatchers =
        Executors.newFixedThreadPool(options.maxConcurrency(), daemonFactory("pipelogiq-delivery"));
    handlers = Executors.newCachedThreadPool(daemonFactory("pipelogiq-handler"));
    monitors =
        Executors.newScheduledThreadPool(
            Math.max(2, options.maxConcurrency()), daemonFactory("pipelogiq-monitor"));
    lifetime = new CompletableFuture<>();
    Thread lifecycle = daemonFactory("pipelogiq-worker").newThread(this::run);
    lifecycle.start();
    return lifetime;
  }

  private void run() {
    Throwable failure = null;
    long reconnectMillis = 2000;
    try {
      while (!stopping) {
        Session session = null;
        ScheduledFuture<?> heartbeat = null;
        long sessionStarted = System.nanoTime();
        try {
          JsonNode response = api.bootstrap(bootstrapRequest());
          session = new Session(response);
          currentSession = session;
          Session captured = session;
          long interval =
              Math.max(
                  100,
                  Math.min(
                      options.heartbeatInterval().toMillis(),
                      response.path("heartbeat").path("intervalSec").asLong(15) * 1000));
          heartbeat =
              monitors.scheduleWithFixedDelay(
                  () -> heartbeat(captured), interval, interval, TimeUnit.MILLISECONDS);
          runTransport(session);
        } catch (ConfigurationException ex) {
          StageDiagnostics.transport(null, null, "worker.configuration.failed", "CONFIGURATION_ERROR", ex);
        } catch (ApiException ex) {
          StageDiagnostics.transport(null, null,
              session == null ? "worker.bootstrap.failed" : "worker.transport.failed",
              "CONTROL_PLANE_ERROR", ex);
        } catch (Exception ex) {
          if (!stopping)
            StageDiagnostics.transport(null, null, "worker.transport.failed", "TRANSPORT_ERROR", ex);
        } finally {
          if (session != null) {
            if (session.ready.get() && System.nanoTime() - sessionStarted >= TimeUnit.SECONDS.toNanos(30))
              reconnectMillis = 2000;
            if (stopping) awaitDrain(options.drainGracePeriod());
            session.valid.set(false);
            for (StageContext context : executing) context.cancel();
            if (heartbeat != null) heartbeat.cancel(true);
            closeTransport();
            notifyShutdown(session);
          }
        }
        if (!stopping) {
          // A remote rejection can be caused by a dependency outage or permissions changing.
          // Stay alive without bypassing authentication; retry until recovery or explicit stop.
          logger.log(System.Logger.Level.WARNING, "Worker reconnecting in {0} ms", reconnectMillis);
          long retryAt = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(reconnectMillis);
          while (!stopping && System.nanoTime() < retryAt)
            pause(Duration.ofMillis(100));
          reconnectMillis = Math.min(30000, reconnectMillis * 2);
        }
      }
    } catch (Throwable ex) {
      failure = ex;
      ready.completeExceptionally(ex);
    } finally {
      stopping = true;
      for (StageContext context : executing) context.cancel();
      closeTransport();
      dispatchers.shutdownNow();
      handlers.shutdownNow();
      monitors.shutdownNow();
      registry.unfreeze();
      running.set(false);
      if (!ready.isDone())
        ready.completeExceptionally(
            new CancellationException("Worker stopped before it became ready."));
      if (failure == null) lifetime.complete(null);
      else lifetime.completeExceptionally(failure);
    }
  }

  protected abstract void runTransport(Session session) throws Exception;

  /** Stop accepting new jobs, leaving existing delivery channels alive for drain/ACK. */
  protected abstract void stopIntake();

  protected abstract void closeTransport();

  protected abstract boolean publishResult(Session session, ObjectNode result, Duration remaining)
      throws Exception;

  protected void markLegacyRunning(Session session, JsonNode stage) throws Exception {
    throw new ConfigurationException("This transport requires execution leases.");
  }

  protected boolean acceptsLegacyDelivery() {
    return false;
  }

  protected boolean brokerConnected() {
    return false;
  }

  protected long queueLag(Session session) {
    return 0;
  }

  protected String workerState(Session session) {
    return session.ready.get() ? "ready" : "starting";
  }

  protected ObjectNode heartbeatMetadata(Session session) {
    ObjectNode metadata = Json.object().put("workerName", options.workerName());
    for (String key : List.of("configVersion"))
      if (session.bootstrap.has(key)) metadata.set(key, session.bootstrap.get(key));
    metadata.put("appId", session.bootstrap.path("application").path("appId").asText());
    metadata.put("brokerType", session.bootstrap.path("messageBroker").path("type").asText());
    return metadata;
  }

  protected final void markReady(Session session) {
    if (session.valid.get() && !stopping) {
      session.ready.set(true);
      heartbeat(session);
      event(session, "INFO", "worker.ready", "Worker connected and listening.");
    }
  }

  protected final boolean intakeActive(Session session) {
    return !stopping && session.valid.get();
  }

  protected final void invalidate(Session session) {
    session.valid.set(false);
  }

  protected final void deliver(Session session, JsonNode payload, Disposition disposition) {
    if (!intakeActive(session)) {
      acknowledge(disposition, true, payload, null);
      return;
    }
    inFlight.incrementAndGet();
    try {
      dispatchers.execute(
          () -> {
            try {
              process(session, payload, disposition);
            } finally {
              inFlight.decrementAndGet();
              synchronized (drainSignal) {
                drainSignal.notifyAll();
              }
            }
          });
    } catch (RejectedExecutionException ex) {
      inFlight.decrementAndGet();
      StageDiagnostics.transport(null, payload, "worker.dispatch.rejected", "DISPATCH_REJECTED", ex);
      acknowledge(disposition, true, payload, null);
    }
  }

  private void process(Session session, JsonNode raw, Disposition delivery) {
    StageContext context = null;
    if (!session.valid.get()) {
      acknowledge(delivery, true, raw, context);
      return;
    }
    if (raw != null && raw.isObject()) raw = StageContext.normalizeDispatch(raw);
    boolean legacy = raw != null && raw.path("executionId").asText("").isBlank();
    if (raw == null
        || !raw.isObject()
        || raw.path("stageId").asLong() <= 0
        || raw.path("stageHandlerName").asText("").isBlank()
        || (legacy && !acceptsLegacyDelivery())) {
      failed.incrementAndGet();
      StageDiagnostics.transport(null, raw, "worker.stage_payload.invalid", "INVALID_STAGE_PAYLOAD", null);
      event(session, "WARN", "worker.stage_payload_invalid", "Received malformed stage payload.");
      acknowledge(delivery, false, raw, context);
      return;
    }
    ObjectNode stage = ((ObjectNode) raw).deepCopy();
    Lease lease = null;
    ScheduledFuture<?> renewal = null;
    String phase = legacy ? "legacy.dispatch" : "lease.acquire";
    try {
      if (legacy) {
        if (legacyAlreadyTerminal(stage)) {
          acknowledge(delivery, false, raw, context);
          processed.incrementAndGet();
          return;
        }
        markLegacyRunning(session, stage);
        lease = new Lease(Instant.now().plus(Duration.ofDays(365)), true);
      } else {
        JsonNode acquired =
            sessionRequest(
                session,
                "/stages/" + stage.path("stageId").asLong() + "/lease/acquire",
                leaseBody(session, stage),
                options.apiTimeout());
        if (!acquired.path("acquired").asBoolean()) {
          acknowledge(delivery, false, raw, context);
          processed.incrementAndGet();
          return;
        }
        lease = new Lease(expiry(acquired), false);
        if (acquired.path("attempt").asInt() > 0) stage.set("attempt", acquired.get("attempt"));
      }
      context = new StageContext(stage);
      phase = "stage.dispatch";
      executing.add(context);
      StageContext captured = context;
      Lease held = lease;
      if (!legacy)
        renewal =
            monitors.scheduleWithFixedDelay(
                () -> renew(session, stage, captured, held), 100, 100, TimeUnit.MILLISECONDS);
      Future<ObjectNode> handler = handlers.submit(() -> registry.execute(stage, captured));
      ObjectNode result = null;
      long timeoutSeconds = stage.path("timeoutSeconds").asLong();
      Instant executionDeadline =
          timeoutSeconds > 0 ? Instant.now().plusSeconds(timeoutSeconds) : Instant.MAX;
      try {
        while (result == null) {
          if (!session.valid.get() || held.lost.get() || !Instant.now().isBefore(held.expires)) {
            StageDiagnostics.transport(context, stage, "worker.execution.fenced",
                !session.valid.get() ? "SESSION_INVALID" : "LEASE_LOST", null);
            context.cancel();
            handler.cancel(true);
            acknowledge(delivery, !held.lost.get() && !session.valid.get(), raw, context);
            return;
          }
          if (!Instant.now().isBefore(executionDeadline)) {
            StageDiagnostics.transport(context, stage, "worker.execution.timeout", "TIMEOUT", null);
            context.cancel();
            handler.cancel(true);
            result =
                StageResult.timeout("Stage handler exceeded its execution timeout.")
                    .toJson(context);
            result.putArray("contextItems");
            break;
          }
          if (context.isCancelled()) {
            handler.cancel(true);
            acknowledge(delivery, !held.lost.get(), raw, context);
            return;
          }
          try {
            result = handler.get(100, TimeUnit.MILLISECONDS);
          } catch (TimeoutException expected) {
            /* monitor cancellation/expiry independently of user code */
          }
        }
      } catch (ExecutionException ex) {
        if (ex.getCause() instanceof CancellationException) {
          acknowledge(delivery, !held.lost.get(), raw, context);
          return;
        }
        throw ex;
      }
      Instant reportDeadline = legacy ? Instant.now().plusSeconds(10) : held.expires;
      phase = "result.publish";
      boolean accepted = false;
      while (session.valid.get() && !held.lost.get() && Instant.now().isBefore(reportDeadline)) {
        try {
          Duration remaining = Duration.between(Instant.now(), reportDeadline);
          accepted =
              publishResult(
                  session,
                  result,
                  remaining.compareTo(options.apiTimeout()) < 0 ? remaining : options.apiTimeout());
          if (!accepted)
            StageDiagnostics.transport(context, stage, "worker.result.rejected", "RESULT_NOT_ACCEPTED", null);
          acknowledge(delivery, false, raw, context);
          if (accepted && result.path("isSuccess").asBoolean()) processed.incrementAndGet();
          else failed.incrementAndGet();
          return;
        } catch (ApiException ex) {
          StageDiagnostics.transport(context, stage, "worker.result.failed", "RESULT_REPORT_ERROR", ex);
          if (ex.statusCode() == 401) {
            invalidate(session);
            acknowledge(delivery, true, raw, context);
            return;
          }
          if (ex.statusCode() == 400
              || ex.statusCode() == 403
              || ex.statusCode() == 404
              || ex.statusCode() == 409
              || ex.statusCode() == 410) {
            failed.incrementAndGet();
            acknowledge(delivery, false, raw, context);
            return;
          }
          waitReportRetry(reportDeadline);
        } catch (Exception ex) {
          StageDiagnostics.transport(context, stage, "worker.result.failed", "RESULT_REPORT_ERROR", ex);
          waitReportRetry(reportDeadline);
        }
      }
      failed.incrementAndGet();
      StageDiagnostics.transport(context, stage, "worker.result.unreported", "RESULT_REPORT_EXHAUSTED", null);
      acknowledge(delivery, !held.lost.get(), raw, context);
    } catch (ApiException ex) {
      StageDiagnostics.transport(context, stage, "worker." + phase + ".failed", "DELIVERY_ERROR", ex);
      if (ex.statusCode() == 401) invalidate(session);
      boolean permanent =
          ex.statusCode() == 400
              || ex.statusCode() == 403
              || ex.statusCode() == 404
              || ex.statusCode() == 410;
      failed.incrementAndGet();
      acknowledge(delivery, !permanent, raw, context);
    } catch (Exception ex) {
      failed.incrementAndGet();
      StageDiagnostics.transport(context, stage, "worker." + phase + ".failed", "DELIVERY_ERROR", ex);
      acknowledge(delivery, true, raw, context);
    } finally {
      if (renewal != null) renewal.cancel(true);
      if (context != null) executing.remove(context);
    }
  }

  private void waitReportRetry(Instant deadline) {
    long remaining = Duration.between(Instant.now(), deadline).toMillis();
    if (remaining > 0) pause(Duration.ofMillis(Math.min(500, remaining)));
  }

  private boolean legacyAlreadyTerminal(ObjectNode stage) {
    if (stage.path("pipelineId").asLong() <= 0) return false;
    JsonNode pipeline = api.getPipeline(stage.path("pipelineId").asLong());
    for (JsonNode item : pipeline.path("stages"))
      if (item.path("id").asLong(item.path("stageId").asLong()) == stage.path("stageId").asLong()) {
        return Set.of("Completed", "Failed", "Cancelled", "Skipped", "WaitingForApproval")
            .contains(item.path("status").asText());
      }
    return false;
  }

  private void renew(Session session, ObjectNode stage, StageContext context, Lease lease) {
    if (!session.valid.get() || lease.lost.get()) {
      context.cancel();
      return;
    }
    Instant now = Instant.now();
    if (!now.isBefore(lease.expires)) {
      StageDiagnostics.transport(context, stage, "worker.lease.expired", "LEASE_EXPIRED", null);
      lease.lost.set(true);
      context.cancel();
      return;
    }
    if (now.isBefore(lease.nextRenew)) return;
    try {
      Duration remaining = Duration.between(now, lease.expires);
      JsonNode response =
          sessionRequest(
              session,
              "/stages/" + stage.path("stageId").asLong() + "/lease/renew",
              leaseBody(session, stage),
              remaining.compareTo(options.apiTimeout()) < 0 ? remaining : options.apiTimeout());
      if (!response.path("acquired").asBoolean()) {
        StageDiagnostics.transport(context, stage, "worker.lease.lost", "LEASE_NOT_RENEWED", null);
        lease.lost.set(true);
        context.cancel();
        return;
      }
      lease.expires = expiry(response);
      lease.scheduleRenew();
    } catch (ApiException ex) {
      StageDiagnostics.transport(context, stage, "worker.lease.renew.failed", "LEASE_RENEW_ERROR", ex);
      if (ex.statusCode() == 401) {
        invalidate(session);
        lease.lost.set(true);
        context.cancel();
      } else lease.nextRenew = Instant.now().plusMillis(250);
    } catch (RuntimeException ex) {
      StageDiagnostics.transport(context, stage, "worker.lease.renew.failed", "LEASE_RENEW_ERROR", ex);
      lease.nextRenew = Instant.now().plusMillis(250);
    }
  }

  private ObjectNode leaseBody(Session session, JsonNode stage) {
    return Json.object()
        .put("workerId", session.workerId)
        .put("executionId", stage.path("executionId").asText());
  }

  protected final JsonNode sessionRequest(
      Session session, String path, Object body, Duration timeout) {
    return api.request("POST", path, body, timeout, session.headers());
  }

  protected final void pause(Duration duration) {
    try {
      Thread.sleep(Math.max(1, duration.toMillis()));
    } catch (InterruptedException ex) {
      Thread.currentThread().interrupt();
    }
  }

  protected final void event(Session session, String level, String type, String message) {
    ObjectNode body = Json.object().put("workerId", session.workerId);
    body.putArray("events")
        .add(
            Json.object()
                .put("ts", Instant.now().toString())
                .put("level", level)
                .put("eventType", type)
                .put("message", message));
    try {
      sessionRequest(session, "/workers/events", body, Duration.ofSeconds(3));
    } catch (RuntimeException ignored) {
      /* diagnostics never fence deliveries */
    }
  }

  private void heartbeat(Session session) {
    if (!session.valid.get()) return;
    Runtime runtime = Runtime.getRuntime();
    ObjectNode body =
        Json.object()
            .put("workerId", session.workerId)
            .put("state", stopping ? "draining" : workerState(session))
            .put("uptimeSec", Duration.between(started, Instant.now()).getSeconds())
            .put("brokerConnected", brokerConnected())
            .put("inFlightJobs", inFlight.get())
            .put("jobsProcessed", processed.get())
            .put("jobsFailed", failed.get())
            .put("queueLag", queueLag(session))
            .put("cpuPercent", cpuPercent())
            .put("memoryMb", (runtime.totalMemory() - runtime.freeMemory()) / (1024d * 1024d));
    body.set("metadata", heartbeatMetadata(session));
    try {
      sessionRequest(session, "/workers/heartbeat", body, options.apiTimeout());
      if (session.ready.get() && session.valid.get() && !stopping) ready.complete(null);
    } catch (ApiException ex) {
      StageDiagnostics.transport(null, null, "worker.heartbeat.failed", "HEARTBEAT_ERROR", ex);
      if (ex.statusCode() == 401 || ex.statusCode() == 403) invalidate(session);
    } catch (RuntimeException ex) {
      StageDiagnostics.transport(null, null, "worker.heartbeat.failed", "HEARTBEAT_ERROR", ex);
      /* a transient heartbeat outage does not stop processing */
    }
  }

  private ObjectNode bootstrapRequest() {
    String host = "unknown";
    try {
      host = InetAddress.getLocalHost().getHostName();
    } catch (Exception ignored) {
    }
    ObjectNode body =
        Json.object()
            .put("workerName", options.workerName())
            .put("instanceId", options.instanceId())
            .put("workerVersion", options.workerVersion())
            .put("sdkVersion", "0.5.1")
            .put(
                "environment",
                options.environment() == null || options.environment().isBlank()
                    ? "prod"
                    : options.environment())
            .put("hostName", host)
            .put("pid", ProcessHandle.current().pid());
    body.set("supportedHandlers", Json.value(registry.names()));
    ObjectNode capabilities = Json.object().put("batchAck", false).put("otel", false);
    options.capabilities().forEach((key, value) -> capabilities.set(key, Json.value(value)));
    body.set("capabilities", capabilities);
    ObjectNode metadata = Json.object();
    options.metadata().forEach((key, value) -> metadata.set(key, Json.value(value)));
    metadata.put("sdk", "java");
    body.set("metadata", metadata);
    return body;
  }

  private synchronized double cpuPercent() {
    long now = System.nanoTime();
    long cpu = ProcessHandle.current().info().totalCpuDuration().orElse(Duration.ZERO).toNanos();
    long elapsed = now - lastCpuSample;
    double percent =
        elapsed > 0
            ? (cpu - lastCpuNanos) * 100d / (elapsed * Runtime.getRuntime().availableProcessors())
            : 0;
    lastCpuSample = now;
    lastCpuNanos = cpu;
    return Double.isFinite(percent) ? Math.max(0, Math.min(100, percent)) : 0;
  }

  private void notifyShutdown(Session session) {
    try {
      sessionRequest(
          session,
          "/workers/shutdown",
          Json.object()
              .put("workerId", session.workerId)
              .put("reason", stopping ? "worker stopping" : "session reconnecting"),
          Duration.ofSeconds(3));
    } catch (RuntimeException ex) {
      StageDiagnostics.transport(null, null, "worker.shutdown.failed", "SHUTDOWN_NOTIFICATION_ERROR", ex);
    }
  }

  protected final List<String> stageQueues(Session session) {
    String pattern = session.bootstrap.path("queues").path("stageNextPattern").asText();
    String appId = session.bootstrap.path("application").path("appId").asText();
    if (pattern.isBlank() || appId.isBlank())
      throw new ConfigurationException(
          "Worker bootstrap has no stage queue pattern/application id.");
    return registry.names().stream()
        .map(name -> pattern.replace("{appId}", appId).replace("{handler}", name))
        .distinct()
        .toList();
  }

  private static Instant expiry(JsonNode response) {
    try {
      return Instant.parse(response.path("leaseExpiresAt").asText());
    } catch (RuntimeException ignored) {
      return Instant.now().plusSeconds(60);
    }
  }

  private void acknowledge(
      Disposition disposition, boolean requeue, JsonNode dispatch, StageContext context) {
    try {
      disposition.complete(requeue);
    } catch (Exception ex) {
      StageDiagnostics.transport(context, dispatch, "worker.ack.failed", "ACKNOWLEDGEMENT_ERROR", ex);
    }
  }

  private void awaitDrain(Duration grace) {
    long deadline = System.nanoTime() + Math.max(0, grace.toNanos());
    synchronized (drainSignal) {
      while (inFlight.get() > 0 && System.nanoTime() < deadline) {
        try {
          TimeUnit.NANOSECONDS.timedWait(drainSignal, Math.max(1, deadline - System.nanoTime()));
        } catch (InterruptedException ex) {
          Thread.currentThread().interrupt();
          return;
        }
      }
    }
  }

  @Override
  public void awaitReady(Duration timeout) {
    try {
      ready.get(timeout.toMillis(), TimeUnit.MILLISECONDS);
    } catch (InterruptedException ex) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException("Interrupted waiting for worker readiness.", ex);
    } catch (ExecutionException | TimeoutException ex) {
      throw new IllegalStateException("Worker did not become ready.", ex);
    }
  }

  @Override
  public void stop(Duration gracePeriod) {
    Objects.requireNonNull(gracePeriod);
    if (gracePeriod.isNegative())
      throw new IllegalArgumentException("Drain grace period must not be negative.");
    if (!running.get()) return;
    stopping = true;
    stopIntake();
    awaitDrain(gracePeriod);
    Session session = currentSession;
    if (session != null) session.valid.set(false);
    for (StageContext context : executing) context.cancel();
    try {
      lifetime.get(10, TimeUnit.SECONDS);
    } catch (InterruptedException ex) {
      Thread.currentThread().interrupt();
    } catch (ExecutionException ex) {
      throw new IllegalStateException("Worker failed.", ex.getCause());
    } catch (TimeoutException ex) {
      closeTransport();
    }
  }

  @Override
  public void close() {
    if (closed.compareAndSet(false, true)) {
      try {
        stop(options.drainGracePeriod());
      } finally {
        try {
          handlerClient.close();
        } finally {
          if (ownsApi) api.close();
        }
      }
    }
  }

  protected static ThreadFactory daemonFactory(String prefix) {
    AtomicInteger counter = new AtomicInteger();
    return task -> {
      Thread thread = new Thread(task, prefix + "-" + counter.incrementAndGet());
      thread.setDaemon(true);
      return thread;
    };
  }

  @FunctionalInterface
  protected interface Disposition {
    void complete(boolean requeue) throws Exception;
  }

  public static final class Session {
    public final JsonNode bootstrap;
    public final String workerId;
    private final String token;
    public final AtomicBoolean valid = new AtomicBoolean(true);
    public final AtomicBoolean ready = new AtomicBoolean();

    Session(JsonNode bootstrap) {
      this.bootstrap = bootstrap.deepCopy();
      workerId = bootstrap.path("workerId").asText();
      token = bootstrap.path("workerSessionToken").asText();
      if (workerId.isBlank() || token.isBlank())
        throw new ConfigurationException("Worker bootstrap returned no session.");
    }

    // Gateway routes also authenticate X-API-Key; a session Bearer token would
    // shadow that API key in servers supporting both authentication schemes.
    public Map<String, String> headers() {
      return Map.of("X-Worker-Session", token);
    }
  }

  private final class Lease {
    volatile Instant expires;
    volatile Instant nextRenew;
    final AtomicBoolean lost = new AtomicBoolean();

    Lease(Instant expires, boolean legacy) {
      this.expires = expires;
      scheduleRenew();
    }

    void scheduleRenew() {
      long half = Math.max(100, Duration.between(Instant.now(), expires).toMillis() / 2);
      nextRenew =
          Instant.now()
              .plusMillis(Math.max(100, Math.min(half, options.leaseRenewInterval().toMillis())));
    }
  }

  public static class ConfigurationException extends RuntimeException {
    public ConfigurationException(String message) {
      super(message);
    }

    public ConfigurationException(String message, Throwable cause) {
      super(message, cause);
    }
  }
}
