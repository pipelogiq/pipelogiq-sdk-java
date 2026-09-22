package io.pipelogiq.sdk.core.client;

import java.time.Duration;

/** The local wait ended; the durable server pipeline is left running. */
public final class PipelineWaitTimeoutException extends RuntimeException {
  private final long pipelineId;
  private final Duration timeout;

  public PipelineWaitTimeoutException(long pipelineId, Duration timeout) {
    super("Pipeline " + pipelineId + " did not finish within " + timeout);
    this.pipelineId = pipelineId;
    this.timeout = timeout;
  }

  public long pipelineId() {
    return pipelineId;
  }

  public Duration timeout() {
    return timeout;
  }
}
