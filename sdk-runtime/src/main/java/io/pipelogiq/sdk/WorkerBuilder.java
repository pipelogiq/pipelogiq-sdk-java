package io.pipelogiq.sdk;

import io.pipelogiq.sdk.amqp.AmqpPipelineRunner;
import io.pipelogiq.sdk.core.api.PipelogiqApiClient;
import io.pipelogiq.sdk.core.execution.WorkerRunner;
import io.pipelogiq.sdk.http.HttpPipelineRunner;
import java.util.*;
import java.util.function.Consumer;

/** Mutable application setup; use one builder per worker. */
public final class WorkerBuilder {
  private PipelogiqConfig config;
  private PipelogiqApiClient api;
  private final List<Consumer<WorkerRunner>> registrations = new ArrayList<>();

  public WorkerBuilder config(String location) {
    return config(PipelogiqConfig.load(location));
  }

  public WorkerBuilder config(PipelogiqConfig value) {
    config = Objects.requireNonNull(value);
    return this;
  }

  /** Borrow a shared transport client, whose lifecycle remains owned by the application. */
  public WorkerBuilder apiClient(PipelogiqApiClient value) {
    api = Objects.requireNonNull(value);
    return this;
  }

  public WorkerBuilder stages(Class<?>... types) {
    Class<?>[] snapshot = types.clone();
    registrations.add(runner -> runner.stages(snapshot));
    return this;
  }

  /** Advanced registration for dependency factories, invocation scopes and agent runtimes. */
  public WorkerBuilder configure(Consumer<WorkerRunner> registration) {
    registrations.add(Objects.requireNonNull(registration));
    return this;
  }

  /** Build without connecting. Useful when an application framework owns the lifecycle. */
  public WorkerHandle build() {
    PipelogiqConfig settings = config == null ? PipelogiqConfig.fromEnvironment() : config;
    PipelogiqApiClient client = api == null ? new PipelogiqApiClient(settings.options()) : api;
    WorkerRunner runner =
        switch (settings.transport()) {
          case HTTP -> new HttpPipelineRunner(settings.options(), client);
          case AMQP -> new AmqpPipelineRunner(settings.options(), client);
        };
    try {
      registrations.forEach(registration -> registration.accept(runner));
      if (runner.registry().names().isEmpty())
        throw new IllegalArgumentException("Register at least one Pipelogiq stage");
      return new WorkerHandle(runner, client, api == null, settings.startupTimeout());
    } catch (RuntimeException | Error error) {
      try {
        runner.close();
      } catch (RuntimeException cleanup) {
        error.addSuppressed(cleanup);
      }
      if (api == null) client.close();
      throw error;
    }
  }

  /** Start and wait for readiness; the returned handle must be closed by its owner. */
  public WorkerHandle start() {
    return build().start();
  }

  /** Standalone process lifecycle, including Ctrl+C/SIGTERM. Does not call System.exit. */
  public void run() {
    try (WorkerHandle worker = build()) {
      Thread hook = new Thread(worker::close, "pipelogiq-shutdown");
      Runtime.getRuntime().addShutdownHook(hook);
      try {
        worker.start();
        worker.awaitTermination();
      } finally {
        try {
          Runtime.getRuntime().removeShutdownHook(hook);
        } catch (IllegalStateException shuttingDown) {
          /* JVM shutdown already owns the hook. */
        }
      }
    }
  }
}
