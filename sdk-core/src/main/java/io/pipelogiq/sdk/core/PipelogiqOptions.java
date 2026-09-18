package io.pipelogiq.sdk.core;

import java.net.URI;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;

/** Immutable application and worker configuration; credentials are never global. */
public final class PipelogiqOptions {
  private final URI apiUrl;
  private final String apiKey, workerName, instanceId, environment, rabbitMqUrl, workerVersion;
  private final Map<String, Object> capabilities, metadata;
  private final Duration apiTimeout, drainGracePeriod, heartbeatInterval, leaseRenewInterval;
  private final int maxConcurrency;
  private final boolean clientOwnedTopology;

  private PipelogiqOptions(Builder b) {
    apiUrl = URI.create(b.apiUrl);
    if (!"http".equals(apiUrl.getScheme()) && !"https".equals(apiUrl.getScheme()))
      throw new IllegalArgumentException("API URL must use HTTP or HTTPS");
    if (apiUrl.getHost() == null
        || apiUrl.getUserInfo() != null
        || apiUrl.getQuery() != null
        || apiUrl.getFragment() != null)
      throw new IllegalArgumentException(
          "API URL must be an absolute URL without credentials, query or fragment");
    apiKey = required(b.apiKey, "apiKey");
    workerName = required(b.workerName, "workerName");
    instanceId = required(b.instanceId, "instanceId");
    environment = b.environment;
    rabbitMqUrl = b.rabbitMqUrl;
    workerVersion = b.workerVersion;
    capabilities = Map.copyOf(b.capabilities);
    metadata = Map.copyOf(b.metadata);
    apiTimeout = positive(b.apiTimeout, "apiTimeout");
    heartbeatInterval = positive(b.heartbeatInterval, "heartbeatInterval");
    leaseRenewInterval = positive(b.leaseRenewInterval, "leaseRenewInterval");
    if (b.drainGracePeriod == null || b.drainGracePeriod.isNegative())
      throw new IllegalArgumentException("drainGracePeriod must not be negative");
    drainGracePeriod = b.drainGracePeriod;
    if (b.maxConcurrency < 1) throw new IllegalArgumentException("maxConcurrency must be positive");
    maxConcurrency = b.maxConcurrency;
    clientOwnedTopology = b.clientOwnedTopology;
  }

  public static String required(String value, String name) {
    if (value == null || value.isBlank()) throw new IllegalArgumentException(name + " is required");
    return value;
  }

  private static Duration positive(Duration value, String name) {
    if (value == null || value.isNegative() || value.isZero())
      throw new IllegalArgumentException(name + " must be positive");
    return value;
  }

  public static Builder builder() {
    return new Builder();
  }

  public URI apiUrl() {
    return apiUrl;
  }

  public String apiKey() {
    return apiKey;
  }

  public String workerName() {
    return workerName;
  }

  public String instanceId() {
    return instanceId;
  }

  public String environment() {
    return environment;
  }

  public String workerVersion() {
    return workerVersion;
  }

  public Map<String, Object> capabilities() {
    return capabilities;
  }

  public Map<String, Object> metadata() {
    return metadata;
  }

  public String rabbitMqUrl() {
    return rabbitMqUrl;
  }

  public Duration apiTimeout() {
    return apiTimeout;
  }

  public Duration drainGracePeriod() {
    return drainGracePeriod;
  }

  public Duration heartbeatInterval() {
    return heartbeatInterval;
  }

  public Duration leaseRenewInterval() {
    return leaseRenewInterval;
  }

  public int maxConcurrency() {
    return maxConcurrency;
  }

  public boolean clientOwnedTopology() {
    return clientOwnedTopology;
  }

  @Override
  public String toString() {
    return "PipelogiqOptions[apiUrl=" + apiUrl + ", workerName=" + workerName + "]";
  }

  public static final class Builder {
    private String apiUrl = "http://localhost:8081",
        apiKey,
        workerName = "java-worker",
        instanceId = UUID.randomUUID().toString(),
        environment = "prod",
        rabbitMqUrl,
        workerVersion = "0.5.0";
    private Map<String, Object> capabilities = Map.of(), metadata = Map.of();
    private Duration apiTimeout = Duration.ofSeconds(30),
        drainGracePeriod = Duration.ofSeconds(30),
        heartbeatInterval = Duration.ofSeconds(5),
        leaseRenewInterval = Duration.ofSeconds(5);
    private int maxConcurrency = 4;
    private boolean clientOwnedTopology;

    public Builder apiUrl(String v) {
      apiUrl = v;
      return this;
    }

    public Builder apiKey(String v) {
      apiKey = v;
      return this;
    }

    public Builder workerName(String v) {
      workerName = v;
      return this;
    }

    public Builder instanceId(String v) {
      instanceId = v;
      return this;
    }

    public Builder environment(String v) {
      environment = v;
      return this;
    }

    public Builder workerVersion(String v) {
      workerVersion = v;
      return this;
    }

    public Builder capabilities(Map<String, Object> v) {
      capabilities = Map.copyOf(v);
      return this;
    }

    public Builder metadata(Map<String, Object> v) {
      metadata = Map.copyOf(v);
      return this;
    }

    public Builder rabbitMqUrl(String v) {
      rabbitMqUrl = v;
      return this;
    }

    public Builder apiTimeout(Duration v) {
      apiTimeout = v;
      return this;
    }

    public Builder drainGracePeriod(Duration v) {
      drainGracePeriod = v;
      return this;
    }

    public Builder heartbeatInterval(Duration v) {
      heartbeatInterval = v;
      return this;
    }

    public Builder leaseRenewInterval(Duration v) {
      leaseRenewInterval = v;
      return this;
    }

    public Builder maxConcurrency(int v) {
      maxConcurrency = v;
      return this;
    }

    public Builder clientOwnedTopology(boolean v) {
      clientOwnedTopology = v;
      return this;
    }

    public PipelogiqOptions build() {
      return new PipelogiqOptions(this);
    }
  }
}
