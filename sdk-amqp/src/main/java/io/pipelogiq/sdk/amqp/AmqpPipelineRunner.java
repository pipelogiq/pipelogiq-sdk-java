package io.pipelogiq.sdk.amqp;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.rabbitmq.client.*;
import io.pipelogiq.sdk.core.Json;
import io.pipelogiq.sdk.core.PipelogiqOptions;
import io.pipelogiq.sdk.core.api.PipelogiqApiClient;
import io.pipelogiq.sdk.core.execution.AbstractWorkerRunner;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;

/** RabbitMQ consumer with mandatory/confirmed result publication and fenced execution leases. */
public final class AmqpPipelineRunner extends AbstractWorkerRunner {
  private volatile Connection connection;
  private volatile Channel publisher;
  private final Map<String, Subscription> consumers = new ConcurrentHashMap<>();
  private final Object publishLock = new Object();

  private record Subscription(Channel channel, String tag) {}

  public AmqpPipelineRunner(PipelogiqOptions options) {
    super(options);
  }

  public AmqpPipelineRunner(PipelogiqOptions options, PipelogiqApiClient api) {
    super(options, api);
  }

  @Override
  protected void runTransport(Session session) throws Exception {
    String url = options.rabbitMqUrl();
    if (url == null || url.isBlank())
      url = session.bootstrap.path("messageBroker").path("connectionString").asText();
    if (url.isBlank())
      throw new ConfigurationException("Worker bootstrap returned no RabbitMQ connection string.");
    ConnectionFactory factory = new ConnectionFactory();
    setBrokerUri(factory, url);
    factory.setAutomaticRecoveryEnabled(
        false); // Full bootstrap reconnect captures renewed credentials and queue configuration.
    factory.setTopologyRecoveryEnabled(false);
    factory.setConnectionTimeout(10000);
    factory.setHandshakeTimeout(10000);
    factory.setRequestedHeartbeat(30);
    factory.setThreadFactory(daemonFactory("pipelogiq-rabbitmq"));
    connection = factory.newConnection("PipelogiqSDK.Java/" + options.workerName());
    publisher = connection.createChannel();
    publisher.confirmSelect();
    List<String> queues = stageQueues(session);
    String resultQueue = session.bootstrap.path("queues").path("stageResult").asText();
    String statusQueue = session.bootstrap.path("queues").path("stageSetStatus").asText();
    if (resultQueue.isBlank() || statusQueue.isBlank())
      throw new ConfigurationException(
          "Worker bootstrap returned incomplete result/status queues.");
    while (intakeActive(session) && connection.isOpen()) {
      boolean resultAvailable = ensureQueue(session, resultQueue);
      boolean statusAvailable = ensureQueue(session, statusQueue);
      if (resultAvailable && statusAvailable) {
        for (String queue : queues) {
          Subscription old = consumers.get(queue);
          if (old != null && !old.channel().isOpen()) consumers.remove(queue, old);
          if (!consumers.containsKey(queue) && ensureQueue(session, queue))
            subscribe(session, queue);
        }
        // Stage queues are server-owned and may appear only after the
        // first pipeline dispatch. Announce the connected session now;
        // heartbeat metadata reports missing subscriptions as degraded.
        markReadyOnce(session);
      }
      Thread.sleep(500);
    }
    stopIntake();
  }

  private volatile Session readySession;

  /** .NET/control-plane convention: a lone trailing slash means the default '/' vhost. */
  static void setBrokerUri(ConnectionFactory factory, String url) throws Exception {
    URI uri = URI.create(url);
    factory.setUri(uri);
    if ("/".equals(uri.getRawPath())) factory.setVirtualHost("/");
  }

  private void markReadyOnce(Session session) {
    if (readySession != session) {
      readySession = session;
      markReady(session);
    }
  }

  private boolean ensureQueue(Session session, String queue) throws Exception {
    if (!probeOrCreate(queue, null)) return false;
    JsonNode broker = session.bootstrap.path("messageBroker");
    if (!broker.path("dlqEnabled").asBoolean()) return true;
    int ttl = broker.path("dlqTtlSec").asInt();
    Map<String, Object> arguments =
        ttl > 0
            ? Map.of(
                "x-message-ttl",
                (long) ttl * 1000,
                "x-dead-letter-exchange",
                "",
                "x-dead-letter-routing-key",
                queue)
            : null;
    return probeOrCreate(queue + ".dlq", arguments);
  }

  private boolean probeOrCreate(String queue, Map<String, Object> arguments) throws Exception {
    try (Channel probe = connection.createChannel()) {
      probe.queueDeclarePassive(queue);
      return true;
    } catch (IOException ex) {
      int code = replyCode(ex);
      if (code == 406)
        throw new ConfigurationException(
            "RabbitMQ queue declaration conflicts with existing topology.", ex);
      if (code != 404) throw ex;
      if (!options.clientOwnedTopology()) return false;
    }
    try (Channel create = connection.createChannel()) {
      create.queueDeclare(queue, true, false, false, arguments);
      return true;
    } catch (IOException ex) {
      if (replyCode(ex) == 406)
        throw new ConfigurationException(
            "RabbitMQ queue declaration conflicts with existing topology.", ex);
      throw ex;
    }
  }

  private void subscribe(Session session, String queue) throws IOException {
    Channel channel = connection.createChannel();
    int prefetch =
        Math.max(
            1,
            Math.min(
                65535,
                session
                    .bootstrap
                    .path("messageBroker")
                    .path("prefetch")
                    .asInt(options.maxConcurrency())));
    channel.basicQos(prefetch);
    String tag =
        channel.basicConsume(
            queue,
            false,
            (consumerTag, delivery) -> {
              JsonNode payload;
              try {
                payload =
                    Json.read(
                        new String(delivery.getBody(), StandardCharsets.UTF_8), JsonNode.class);
              } catch (RuntimeException ex) {
                payload = null;
              }
              deliver(
                  session,
                  payload,
                  requeue -> {
                    if (requeue
                        && session.bootstrap.path("messageBroker").path("dlqEnabled").asBoolean()
                        && session.valid.get()) {
                      try {
                        publish(
                            queue + ".dlq",
                            delivery.getBody(),
                            delivery.getProperties(),
                            Duration.ofSeconds(5));
                        synchronized (channel) {
                          channel.basicAck(delivery.getEnvelope().getDeliveryTag(), false);
                        }
                        return;
                      } catch (Exception ignored) {
                        /* Keep original delivery when confirmed retry publication fails. */
                      }
                    }
                    synchronized (channel) {
                      if (channel.isOpen()) {
                        if (requeue)
                          channel.basicNack(delivery.getEnvelope().getDeliveryTag(), false, true);
                        else channel.basicAck(delivery.getEnvelope().getDeliveryTag(), false);
                      }
                    }
                  });
            },
            consumerTag -> {
              Subscription cancelled = consumers.remove(queue);
              if (cancelled != null) closeChannel(cancelled.channel());
            });
    consumers.put(queue, new Subscription(channel, tag));
  }

  @Override
  protected boolean publishResult(Session session, ObjectNode result, Duration remaining)
      throws Exception {
    publish(
        session.bootstrap.path("queues").path("stageResult").asText(),
        Json.write(result).getBytes(StandardCharsets.UTF_8),
        null,
        remaining);
    return true;
  }

  @Override
  protected boolean acceptsLegacyDelivery() {
    return true;
  }

  @Override
  protected boolean brokerConnected() {
    Connection broker = connection;
    return broker != null && broker.isOpen();
  }

  @Override
  protected String workerState(Session session) {
    return brokerConnected() && consumers.size() == stageQueues(session).size()
        ? "ready"
        : "degraded";
  }

  @Override
  protected ObjectNode heartbeatMetadata(Session session) {
    ObjectNode metadata = super.heartbeatMetadata(session);
    List<String> queues = stageQueues(session);
    List<String> missing = queues.stream().filter(queue -> !consumers.containsKey(queue)).toList();
    metadata
        .put("stageNextQueuesActive", consumers.size())
        .put("stageNextQueuesTotal", queues.size())
        .put("stageNextQueuesMissing", missing.size());
    metadata.set("stageNextQueuesMissingNames", Json.value(missing));
    return metadata;
  }

  @Override
  protected long queueLag(Session session) {
    Connection broker = connection;
    if (broker == null || !broker.isOpen()) return 0;
    try (Channel probe = broker.createChannel()) {
      long lag = 0;
      for (String queue : consumers.keySet())
        lag += probe.queueDeclarePassive(queue).getMessageCount();
      return lag;
    } catch (Exception ignored) {
      return 0;
    }
  }

  @Override
  protected void markLegacyRunning(Session session, JsonNode stage) throws Exception {
    ObjectNode body =
        Json.object().put("stageId", stage.path("stageId").asLong()).put("status", "Running");
    publish(
        session.bootstrap.path("queues").path("stageSetStatus").asText(),
        Json.write(body).getBytes(StandardCharsets.UTF_8),
        null,
        Duration.ofSeconds(10));
  }

  private void publish(
      String queue, byte[] payload, AMQP.BasicProperties original, Duration timeout)
      throws Exception {
    synchronized (publishLock) {
      ConfirmedPublisher.publish(publisher, queue, payload, original, timeout);
    }
  }

  @Override
  protected void stopIntake() {
    for (Subscription subscription : consumers.values()) {
      try {
        synchronized (subscription.channel()) {
          if (subscription.channel().isOpen())
            subscription.channel().basicCancel(subscription.tag());
        }
      } catch (Exception ignored) {
      }
    }
  }

  @Override
  protected void closeTransport() {
    for (Subscription subscription : consumers.values()) closeChannel(subscription.channel());
    consumers.clear();
    synchronized (publishLock) {
      closeChannel(publisher);
      publisher = null;
    }
    Connection old = connection;
    connection = null;
    if (old != null) {
      try {
        old.close(1000);
      } catch (Exception ignored) {
        old.abort();
      }
    }
  }

  private static void closeChannel(Channel channel) {
    if (channel != null) {
      try {
        if (channel.isOpen()) channel.close();
      } catch (Exception ignored) {
        try {
          channel.abort();
        } catch (Exception alsoIgnored) {
        }
      }
    }
  }

  private static int replyCode(Throwable failure) {
    for (Throwable cause = failure; cause != null; cause = cause.getCause())
      if (cause instanceof ShutdownSignalException signal
          && signal.getReason() instanceof AMQP.Channel.Close close) return close.getReplyCode();
    return 0;
  }
}
