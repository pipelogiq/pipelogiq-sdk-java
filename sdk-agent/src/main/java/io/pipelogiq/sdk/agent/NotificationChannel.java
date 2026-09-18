package io.pipelogiq.sdk.agent;

import io.pipelogiq.sdk.agent.model.*;
import io.pipelogiq.sdk.core.execution.StageContext;

@FunctionalInterface
public interface NotificationChannel {
  void send(ReplyTarget target, Notification notification, StageContext context) throws Exception;
}
