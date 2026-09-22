package io.pipelogiq.sdk.spring;

import io.pipelogiq.sdk.PipelogiqConfig;
import java.time.Duration;
import java.util.*;
import org.springframework.boot.context.properties.ConfigurationProperties;

/** Settings bound from application.yml, properties and the Spring Environment. */
@ConfigurationProperties(prefix = "pipelogiq", ignoreUnknownFields = false)
public final class PipelogiqProperties {
  private String apiUrl = "http://localhost:8081";
  private String apiKey = null;
  private String workerName = "java-worker";
  private String environment = "prod";
  private String transport = "http";
  private int maxConcurrency = 4;
  private Duration apiTimeout = Duration.ofSeconds(30);
  private Duration drainGracePeriod = Duration.ofSeconds(30);
  private Duration startupTimeout = Duration.ofSeconds(30);
  private Duration heartbeatInterval = Duration.ofSeconds(5);
  private Duration leaseRenewInterval = Duration.ofSeconds(5);
  private boolean autoStartup = true;
  private Amqp amqp = new Amqp();

  public String getApiUrl() {
    return apiUrl;
  }

  public void setApiUrl(String value) {
    apiUrl = value;
  }

  public String getApiKey() {
    return apiKey;
  }

  public void setApiKey(String value) {
    apiKey = value;
  }

  public String getWorkerName() {
    return workerName;
  }

  public void setWorkerName(String value) {
    workerName = value;
  }

  public String getEnvironment() {
    return environment;
  }

  public void setEnvironment(String value) {
    environment = value;
  }

  public String getTransport() {
    return transport;
  }

  public void setTransport(String value) {
    transport = value;
  }

  public int getMaxConcurrency() {
    return maxConcurrency;
  }

  public void setMaxConcurrency(int value) {
    maxConcurrency = value;
  }

  public Duration getApiTimeout() {
    return apiTimeout;
  }

  public void setApiTimeout(Duration value) {
    apiTimeout = value;
  }

  public Duration getDrainGracePeriod() {
    return drainGracePeriod;
  }

  public void setDrainGracePeriod(Duration value) {
    drainGracePeriod = value;
  }

  public Duration getStartupTimeout() {
    return startupTimeout;
  }

  public void setStartupTimeout(Duration value) {
    startupTimeout = value;
  }

  public Duration getHeartbeatInterval() {
    return heartbeatInterval;
  }

  public void setHeartbeatInterval(Duration value) {
    heartbeatInterval = value;
  }

  public Duration getLeaseRenewInterval() {
    return leaseRenewInterval;
  }

  public void setLeaseRenewInterval(Duration value) {
    leaseRenewInterval = value;
  }

  public boolean getAutoStartup() {
    return autoStartup;
  }

  public void setAutoStartup(boolean value) {
    autoStartup = value;
  }

  public Amqp getAmqp() {
    return amqp;
  }

  public void setAmqp(Amqp value) {
    amqp = value;
  }

  public static final class Amqp {
    private String url;

    public String getUrl() {
      return url;
    }

    public void setUrl(String value) {
      url = value;
    }
  }

  public PipelogiqConfig configuration() {
    Map<String, Object> values = new LinkedHashMap<>();
    if (apiUrl != null) values.put("api-url", apiUrl);
    if (apiKey != null) values.put("api-key", apiKey);
    if (workerName != null) values.put("worker-name", workerName);
    if (environment != null) values.put("environment", environment);
    if (transport != null) values.put("transport", transport);
    values.put("max-concurrency", maxConcurrency);
    if (apiTimeout != null) values.put("api-timeout", apiTimeout.toString());
    if (drainGracePeriod != null) values.put("drain-grace-period", drainGracePeriod.toString());
    if (startupTimeout != null) values.put("startup-timeout", startupTimeout.toString());
    if (heartbeatInterval != null) values.put("heartbeat-interval", heartbeatInterval.toString());
    if (leaseRenewInterval != null)
      values.put("lease-renew-interval", leaseRenewInterval.toString());
    if (amqp != null && amqp.url != null) values.put("amqp", Map.of("url", amqp.url));
    return PipelogiqConfig.from(values, Map.of());
  }
}
