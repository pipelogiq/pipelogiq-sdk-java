package io.pipelogiq.sdk;

import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;
import io.pipelogiq.sdk.core.PipelogiqOptions;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.*;
import java.util.regex.Pattern;

/** Validated immutable settings. Precedence: defaults, YAML, then PIPELOGIQ_* environment. */
public record PipelogiqConfig(
    PipelogiqOptions options, Transport transport, Duration startupTimeout) {
  public enum Transport {
    HTTP,
    AMQP
  }

  private static final Set<String> KEYS =
      Set.of(
          "api-url",
          "api-key",
          "worker-name",
          "environment",
          "transport",
          "max-concurrency",
          "api-timeout",
          "drain-grace-period",
          "startup-timeout",
          "heartbeat-interval",
          "lease-renew-interval",
          "amqp");
  private static final Map<String, String> ENV_KEYS =
      Map.ofEntries(
          Map.entry("PIPELOGIQ_API_URL", "api-url"),
          Map.entry("PIPELOGIQ_API_KEY", "api-key"),
          Map.entry("PIPELOGIQ_WORKER_NAME", "worker-name"),
          Map.entry("PIPELOGIQ_ENVIRONMENT", "environment"),
          Map.entry("PIPELOGIQ_TRANSPORT", "transport"),
          Map.entry("PIPELOGIQ_MAX_CONCURRENCY", "max-concurrency"),
          Map.entry("PIPELOGIQ_API_TIMEOUT", "api-timeout"),
          Map.entry("PIPELOGIQ_DRAIN_GRACE_PERIOD", "drain-grace-period"),
          Map.entry("PIPELOGIQ_STARTUP_TIMEOUT", "startup-timeout"),
          Map.entry("PIPELOGIQ_HEARTBEAT_INTERVAL", "heartbeat-interval"),
          Map.entry("PIPELOGIQ_LEASE_RENEW_INTERVAL", "lease-renew-interval"));
  private static final Pattern VARIABLE =
      Pattern.compile("\\$\\{([A-Za-z_][A-Za-z0-9_]*)(?::([^}]*))?}");

  public PipelogiqConfig {
    Objects.requireNonNull(options);
    Objects.requireNonNull(transport);
    if (startupTimeout == null || startupTimeout.isZero() || startupTimeout.isNegative())
      throw new IllegalArgumentException("pipelogiq.startup-timeout must be positive");
  }

  public static PipelogiqConfig load(String location) {
    return load(location, System.getenv());
  }

  /**
   * Explicit environment allows deterministic applications and tests without changing process
   * state.
   */
  public static PipelogiqConfig load(String location, Map<String, String> environment) {
    Objects.requireNonNull(location, "Configuration location");
    try (InputStream input =
        location.startsWith("classpath:")
            ? Thread.currentThread()
                .getContextClassLoader()
                .getResourceAsStream(location.substring(10).replaceFirst("^/", ""))
            : Files.newInputStream(Path.of(location))) {
      if (input == null)
        throw new IllegalArgumentException("Pipelogiq configuration resource was not found");
      var mapper =
          new ObjectMapper(
              YAMLFactory.builder().enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION).build());
      JsonNode document = mapper.readTree(input);
      if (document == null
          || !document.isObject()
          || document.size() != 1
          || !document.path("pipelogiq").isObject())
        throw new IllegalArgumentException("Configuration must contain a pipelogiq mapping");
      Map<String, Object> values = new LinkedHashMap<>();
      document
          .get("pipelogiq")
          .fields()
          .forEachRemaining(
              e -> values.put(e.getKey(), mapper.convertValue(e.getValue(), Object.class)));
      return from(values, environment);
    } catch (IOException e) {
      // YAML parser errors can contain source snippets, including credentials.
      throw new IllegalArgumentException(
          "Cannot read Pipelogiq configuration; check path and YAML syntax");
    }
  }

  public static PipelogiqConfig fromEnvironment() {
    return from(Map.of(), System.getenv());
  }

  /** Values are the contents of the pipelogiq mapping, without the outer key. */
  public static PipelogiqConfig from(Map<String, ?> values, Map<String, String> environment) {
    Objects.requireNonNull(values);
    Objects.requireNonNull(environment);
    for (String key : values.keySet())
      if (!KEYS.contains(key))
        throw new IllegalArgumentException("Unknown Pipelogiq configuration property: " + key);
    Map<String, Object> merged = new LinkedHashMap<>(values);
    ENV_KEYS.forEach(
        (env, key) -> {
          if (environment.containsKey(env)) merged.put(key, environment.get(env));
        });
    var builder = PipelogiqOptions.builder();
    String transport = text(merged, "transport", "http", environment);
    Transport selected;
    try {
      selected = Transport.valueOf(transport.toUpperCase(Locale.ROOT));
    } catch (IllegalArgumentException e) {
      throw new IllegalArgumentException("pipelogiq.transport must be http or amqp");
    }
    String apiUrl = text(merged, "api-url", "http://localhost:8081", environment);
    try {
      java.net.URI uri = java.net.URI.create(apiUrl);
      if (!Set.of("http", "https").contains(uri.getScheme())
          || uri.getHost() == null
          || uri.getUserInfo() != null
          || uri.getQuery() != null
          || uri.getFragment() != null) throw new IllegalArgumentException();
    } catch (RuntimeException invalid) {
      throw new IllegalArgumentException(
          "pipelogiq.api-url must be an HTTP(S) endpoint without credentials, query or fragment");
    }
    builder.apiUrl(apiUrl);
    builder.apiKey(text(merged, "api-key", null, environment));
    builder.workerName(text(merged, "worker-name", "java-worker", environment));
    builder.environment(text(merged, "environment", "prod", environment));
    try {
      builder.maxConcurrency(Integer.parseInt(text(merged, "max-concurrency", "4", environment)));
    } catch (IllegalArgumentException e) {
      throw new IllegalArgumentException("pipelogiq.max-concurrency must be a positive integer");
    }
    builder.apiTimeout(duration(text(merged, "api-timeout", "30s", environment), "api-timeout"));
    builder.drainGracePeriod(
        duration(text(merged, "drain-grace-period", "30s", environment), "drain-grace-period"));
    builder.heartbeatInterval(
        duration(text(merged, "heartbeat-interval", "5s", environment), "heartbeat-interval"));
    builder.leaseRenewInterval(
        duration(text(merged, "lease-renew-interval", "5s", environment), "lease-renew-interval"));
    Object amqp = merged.get("amqp");
    String broker = null;
    if (amqp != null) {
      if (!(amqp instanceof Map<?, ?> map) || map.keySet().stream().anyMatch(k -> !"url".equals(k)))
        throw new IllegalArgumentException("pipelogiq.amqp supports only the url property");
      Object url = ((Map<?, ?>) amqp).get("url");
      if (url != null && !environment.containsKey("PIPELOGIQ_RABBITMQ_URL"))
        broker = resolve(scalar(url, "amqp.url"), environment);
    }
    if (environment.containsKey("PIPELOGIQ_RABBITMQ_URL"))
      broker = environment.get("PIPELOGIQ_RABBITMQ_URL");
    if (broker != null && !broker.isBlank()) builder.rabbitMqUrl(broker);
    return new PipelogiqConfig(
        builder.build(),
        selected,
        duration(text(merged, "startup-timeout", "30s", environment), "startup-timeout"));
  }

  private static String text(
      Map<String, ?> values, String key, String fallback, Map<String, String> env) {
    Object value = values.get(key);
    return value == null ? fallback : resolve(scalar(value, key), env);
  }

  private static String scalar(Object value, String key) {
    if (!(value instanceof String || value instanceof Number))
      throw new IllegalArgumentException("pipelogiq." + key + " must be a scalar value");
    return value.toString();
  }

  private static String resolve(String text, Map<String, String> env) {
    var matcher = VARIABLE.matcher(text);
    var result = new StringBuilder();
    while (matcher.find()) {
      String value = env.get(matcher.group(1));
      if (value == null) value = matcher.group(2);
      if (value == null)
        throw new IllegalArgumentException(
            "Required environment variable is missing: " + matcher.group(1));
      matcher.appendReplacement(result, java.util.regex.Matcher.quoteReplacement(value));
    }
    matcher.appendTail(result);
    if (result.indexOf("${") >= 0)
      throw new IllegalArgumentException("Unresolved configuration placeholder");
    return result.toString();
  }

  private static Duration duration(String text, String key) {
    try {
      if (text.startsWith("P")) return Duration.parse(text);
      var match = Pattern.compile("([0-9]+)(ms|s|m|h)").matcher(text);
      if (!match.matches()) throw new IllegalArgumentException();
      long value = Long.parseLong(match.group(1));
      return switch (match.group(2)) {
        case "ms" -> Duration.ofMillis(value);
        case "s" -> Duration.ofSeconds(value);
        case "m" -> Duration.ofMinutes(value);
        default -> Duration.ofHours(value);
      };
    } catch (RuntimeException e) {
      throw new IllegalArgumentException(
          "pipelogiq." + key + " requires a duration such as 30s or PT30S");
    }
  }
}
