package io.pipelogiq.sdk.core;

import io.pipelogiq.sdk.core.api.PipelogiqApiClient;
import java.util.concurrent.CompletableFuture;

/** Explicit decisions for stages waiting for human approval. */
public final class StageOperations {
  private final PipelogiqClient client;

  StageOperations(PipelogiqClient client) {
    this.client = client;
  }

  public void approve(long id) {
    PipelogiqApiClient.await(approveAsync(id));
  }

  public CompletableFuture<Void> approveAsync(long id) {
    return client.execute(() -> client.api().resumeStageAsync(id, true, null), ignored -> null);
  }

  public void reject(long id, String reason) {
    PipelogiqApiClient.await(rejectAsync(id, reason));
  }

  public CompletableFuture<Void> rejectAsync(long id, String reason) {
    return client.execute(() -> client.api().resumeStageAsync(id, false, reason), ignored -> null);
  }
}
