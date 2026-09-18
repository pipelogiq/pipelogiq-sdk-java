package io.pipelogiq.sdk.agent.telegram;

import java.time.Duration;
import java.util.*;

public final class TelegramOptions {
  public String botToken, apiBaseUrl = "https://api.telegram.org";
  public int pollTimeoutSeconds = 25;
  public long maxFileSizeBytes = 20L * 1024 * 1024;
  public Duration requestTimeout = Duration.ofSeconds(75);
  public Set<Long> allowedChatIds = new HashSet<>();
  public VoiceTranscriber voiceTranscriber;

  @FunctionalInterface
  public interface VoiceTranscriber {
    String transcribe(byte[] audio, String mimeType) throws Exception;
  }

  public TelegramOptions(String botToken) {
    this.botToken = botToken;
  }

  public TelegramOptions validate() {
    if (botToken == null || botToken.isBlank())
      throw new IllegalArgumentException("Telegram bot token required");
    if (pollTimeoutSeconds < 1
        || pollTimeoutSeconds > 60
        || maxFileSizeBytes < 1
        || maxFileSizeBytes > Integer.MAX_VALUE - 1)
      throw new IllegalArgumentException("Invalid Telegram limits");
    return this;
  }
}
