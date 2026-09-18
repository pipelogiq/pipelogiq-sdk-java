package io.pipelogiq.sdk.agent;

import io.pipelogiq.sdk.agent.model.*;
import io.pipelogiq.sdk.core.execution.StageContext;
import java.util.*;

/** Explicit routes, tg/channel-prefixed session routes, and an optional legacy session notifier. */
public final class NotificationRouter {
  @FunctionalInterface
  public interface SessionNotifier {
    void send(String sessionId, Notification notification, StageContext context) throws Exception;
  }

  private final Map<String, NotificationChannel> channels =
      new java.util.concurrent.ConcurrentHashMap<>();
  private SessionNotifier fallback;

  public NotificationRouter register(String name, NotificationChannel channel) {
    if (channels.putIfAbsent(canonical(name), Objects.requireNonNull(channel)) != null)
      throw new IllegalArgumentException("Duplicate notification channel: " + name);
    return this;
  }

  public NotificationRouter fallback(SessionNotifier notifier) {
    if (fallback != null) throw new IllegalStateException("Ambiguous session notifier");
    fallback = Objects.requireNonNull(notifier);
    return this;
  }

  public void send(StageContext context, Notification notification) throws Exception {
    context.throwIfCancelled();
    ReplyTarget target = context.get(AgentConstants.REPLY_TARGET, ReplyTarget.class);
    String session = context.get(AgentConstants.SESSION_ID, String.class);
    if (target == null && session != null) {
      int split = session.indexOf(':');
      if (split > 0 && split < session.length() - 1)
        target =
            new ReplyTarget(
                canonical(session.substring(0, split)), session.substring(split + 1), Map.of());
      else
        try {
          target = ReplyTarget.telegram(Long.parseLong(session));
        } catch (NumberFormatException ignored) {
        }
    }
    if (target == null) {
      if (fallback != null && session != null && !session.isBlank()) {
        fallback.send(session, notification, context);
        return;
      }
      throw new IllegalStateException("No agent reply target or session notifier");
    }
    NotificationChannel channel = channels.get(canonical(target.channel()));
    if (channel == null)
      throw new IllegalStateException("No notification channel: " + target.channel());
    channel.send(target, notification, context);
  }

  private static String canonical(String name) {
    String channel = name.trim().toLowerCase(Locale.ROOT);
    return channel.equals("tg") ? "telegram" : channel;
  }
}
