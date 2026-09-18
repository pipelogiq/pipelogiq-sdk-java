package io.pipelogiq.sdk.amqp;

import static org.junit.jupiter.api.Assertions.*;

import com.rabbitmq.client.*;
import java.io.IOException;
import java.lang.reflect.Proxy;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.*;
import org.junit.jupiter.api.Test;

class ConfirmedPublisherTest {
  @Test
  void dotnetBrokerUrlsMapTrailingSlashToDefaultVirtualHost() throws Exception {
    for (String url : List.of("amqp://localhost/", "amqp://localhost", "amqp://localhost/%2F")) {
      var factory = new ConnectionFactory();
      AmqpPipelineRunner.setBrokerUri(factory, url);
      assertEquals("/", factory.getVirtualHost());
    }
    var custom = new ConnectionFactory();
    AmqpPipelineRunner.setBrokerUri(custom, "amqp://localhost/my%2Ftenant");
    assertEquals("my/tenant", custom.getVirtualHost());
  }

  @Test
  void successRequiresMandatoryRoutingAndConfirmsWithPersistentProperties() throws Exception {
    FakeChannel fake = new FakeChannel();
    ConfirmedPublisher.publish(fake.channel, "result", new byte[] {1}, null, Duration.ofSeconds(2));
    assertEquals(List.of("publish", "confirm", "remove"), fake.actions);
    assertTrue(fake.mandatory);
    assertEquals("result", fake.queue);
    assertEquals(2, fake.properties.getDeliveryMode());
    assertEquals("application/json", fake.properties.getContentType());
    assertNotNull(fake.properties.getMessageId());
    assertEquals(2000, fake.confirmTimeout);
  }

  @Test
  void brokerReturnIsFailureEvenWhenPublishWasConfirmed() {
    FakeChannel fake = new FakeChannel();
    fake.returnMessage = true;
    assertThrows(
        IOException.class,
        () ->
            ConfirmedPublisher.publish(
                fake.channel, "missing", new byte[] {1}, null, Duration.ofSeconds(2)));
    assertEquals(List.of("publish", "confirm", "remove"), fake.actions);
  }

  @Test
  void confirmationTimeoutFailsAndAlwaysUnsubscribesCallback() {
    FakeChannel fake = new FakeChannel();
    fake.confirmFailure = new TimeoutException("timeout");
    assertThrows(
        TimeoutException.class,
        () ->
            ConfirmedPublisher.publish(
                fake.channel, "result", new byte[] {1}, null, Duration.ofSeconds(2)));
    assertEquals(List.of("publish", "confirm", "remove"), fake.actions);
  }

  @Test
  void retryPreservesMessageIdentityHeadersAndContentType() throws Exception {
    FakeChannel fake = new FakeChannel();
    var properties =
        new AMQP.BasicProperties.Builder()
            .contentType("application/custom")
            .messageId("id")
            .headers(Map.of("attempt", 3))
            .build();
    ConfirmedPublisher.publish(
        fake.channel, "retry", new byte[] {1}, properties, Duration.ofMinutes(1));
    assertEquals("id", fake.properties.getMessageId());
    assertEquals(properties.getHeaders(), fake.properties.getHeaders());
    assertEquals("application/custom", fake.properties.getContentType());
    assertEquals(10000, fake.confirmTimeout);
  }

  @Test
  void closedPublisherFailsWithoutPublishing() {
    FakeChannel fake = new FakeChannel();
    fake.open = false;
    assertThrows(
        IOException.class,
        () ->
            ConfirmedPublisher.publish(
                fake.channel, "result", new byte[0], null, Duration.ofSeconds(1)));
    assertTrue(fake.actions.isEmpty());
  }

  private static class FakeChannel {
    boolean open = true, returnMessage, mandatory;
    String queue;
    long confirmTimeout;
    Exception confirmFailure;
    ReturnCallback callback;
    AMQP.BasicProperties properties;
    List<String> actions = new ArrayList<>();
    final ReturnListener listener = (code, text, exchange, key, props, body) -> {};
    final Channel channel =
        (Channel)
            Proxy.newProxyInstance(
                Channel.class.getClassLoader(),
                new Class[] {Channel.class},
                (proxy, method, args) -> {
                  switch (method.getName()) {
                    case "isOpen":
                      return open;
                    case "addReturnListener":
                      callback = (ReturnCallback) args[0];
                      return listener;
                    case "removeReturnListener":
                      actions.add("remove");
                      return true;
                    case "basicPublish":
                      actions.add("publish");
                      queue = (String) args[1];
                      mandatory = (boolean) args[2];
                      properties = (AMQP.BasicProperties) args[3];
                      if (returnMessage)
                        callback.handle(
                            new Return(312, "NO_ROUTE", "", queue, properties, (byte[]) args[4]));
                      return null;
                    case "waitForConfirmsOrDie":
                      actions.add("confirm");
                      confirmTimeout = (long) args[0];
                      if (confirmFailure != null) throw confirmFailure;
                      return null;
                    default:
                      throw new UnsupportedOperationException(method.getName());
                  }
                });
  }
}
