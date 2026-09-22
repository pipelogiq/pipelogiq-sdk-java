package io.pipelogiq.sdk;

import io.pipelogiq.sdk.core.PipelogiqClient;

/** Application entry point. Configuration owns transport details; stages contain business logic. */
public final class Pipelogiq {
  private Pipelogiq() {}

  public static WorkerBuilder worker() {
    return new WorkerBuilder();
  }

  public static PipelogiqClient connect(String configuration) {
    return connect(PipelogiqConfig.load(configuration));
  }

  public static PipelogiqClient connect(PipelogiqConfig configuration) {
    return new PipelogiqClient(configuration.options());
  }
}
