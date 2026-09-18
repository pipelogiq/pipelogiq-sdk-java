package io.pipelogiq.sdk.agent.model;

import java.util.Map;

public record ReplyTarget(String channel, String address, Map<String, String> metadata) {
  public ReplyTarget {
    metadata = metadata == null ? Map.of() : Map.copyOf(metadata);
  }

  public static ReplyTarget telegram(long chatId) {
    return new ReplyTarget("telegram", Long.toString(chatId), Map.of());
  }
}
