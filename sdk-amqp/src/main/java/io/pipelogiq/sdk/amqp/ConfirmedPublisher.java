package io.pipelogiq.sdk.amqp;

import com.rabbitmq.client.*;
import java.io.IOException;
import java.time.Duration;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Publication succeeds only after both routing and publisher confirmation succeed. Caller
 * serializes channel access.
 */
final class ConfirmedPublisher {
  private ConfirmedPublisher() {}

  static void publish(
      Channel channel,
      String queue,
      byte[] payload,
      AMQP.BasicProperties original,
      Duration timeout)
      throws Exception {
    if (channel == null || !channel.isOpen())
      throw new IOException("RabbitMQ publisher is not available.");
    String messageId =
        original != null && original.getMessageId() != null
            ? original.getMessageId()
            : UUID.randomUUID().toString();
    AMQP.BasicProperties properties =
        new AMQP.BasicProperties.Builder()
            .contentType(
                original != null && original.getContentType() != null
                    ? original.getContentType()
                    : "application/json")
            .deliveryMode(2)
            .messageId(messageId)
            .headers(original == null ? null : original.getHeaders())
            .build();
    AtomicReference<Return> returned = new AtomicReference<>();
    ReturnCallback callback =
        message -> {
          if (Objects.equals(messageId, message.getProperties().getMessageId()))
            returned.set(message);
        };
    ReturnListener listener = channel.addReturnListener(callback);
    try {
      channel.basicPublish("", queue, true, properties, payload);
      channel.waitForConfirmsOrDie(Math.max(1, Math.min(10000, timeout.toMillis())));
      if (returned.get() != null)
        throw new IOException("RabbitMQ result publication was unroutable.");
    } finally {
      channel.removeReturnListener(listener);
    }
  }
}
