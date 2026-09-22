package io.pipelogiq.sdk.spring;

import io.pipelogiq.sdk.WorkerHandle;
import org.springframework.context.SmartLifecycle;

/** No JVM-global hooks: the application context owns startup and shutdown. */
public final class PipelogiqWorkerLifecycle implements SmartLifecycle {
  private final WorkerHandle worker;
  private final boolean autoStartup;

  PipelogiqWorkerLifecycle(WorkerHandle worker, boolean autoStartup) {
    this.worker = worker;
    this.autoStartup = autoStartup;
  }

  @Override
  public void start() {
    worker.start();
  }

  @Override
  public void stop() {
    worker.close();
  }

  @Override
  public void stop(Runnable callback) {
    try {
      stop();
    } finally {
      callback.run();
    }
  }

  @Override
  public boolean isRunning() {
    return worker.isRunning();
  }

  @Override
  public boolean isAutoStartup() {
    return autoStartup;
  }

  @Override
  public int getPhase() {
    return Integer.MAX_VALUE - 100;
  }
}
