package io.pipelogiq.sdk.agent.telegram;

import io.pipelogiq.sdk.agent.AgentRuntime;
import io.pipelogiq.sdk.core.api.PipelogiqApiClient;
import java.util.Objects;

/** Wires inbound polling and outbound replies using the same bot; construction sends nothing. */
public final class TelegramAgent implements AutoCloseable {
  private final TelegramBotClient bot;
  private final TelegramAgentChannel channel;

  public TelegramAgent(TelegramOptions options, PipelogiqApiClient api) {
    Objects.requireNonNull(options).validate();
    bot = new TelegramBotClient(options);
    channel = new TelegramAgentChannel(options, bot, Objects.requireNonNull(api));
  }

  /** Call before starting the worker. The API client remains owned by its caller. */
  public TelegramAgent attachTo(AgentRuntime runtime) {
    Objects.requireNonNull(runtime).notificationChannel("telegram", bot);
    return this;
  }

  public void start() {
    channel.start();
  }

  public TelegramAgentChannel channel() {
    return channel;
  }

  public void close() {
    channel.close();
  }
}
