package io.pipelogiq.sdk.core;

import io.pipelogiq.sdk.core.api.PipelogiqApiClient;
import io.pipelogiq.sdk.core.builders.LogBuilder;
import io.pipelogiq.sdk.core.client.LogLevel;
import io.pipelogiq.sdk.core.client.LogResponse;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;

/** Application log builder. Stage logs belong to StageContext instead. */
public final class LogDraft {
  private final PipelogiqClient client;
  private final LogBuilder builder;

  LogDraft(PipelogiqClient client, LogLevel level, String message) {
    this.client = client;
    builder = LogBuilder.create(Objects.requireNonNull(level).wireValue(), message, client.api());
  }

  public LogDraft label(String key, String value) {
    builder.addLabel(key, value);
    return this;
  }

  public LogResponse send() {
    return PipelogiqApiClient.await(sendAsync());
  }

  public CompletableFuture<LogResponse> sendAsync() {
    return client.execute(builder::sendAsync, LogResponse::new);
  }
}
