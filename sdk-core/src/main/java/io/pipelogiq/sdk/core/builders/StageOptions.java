package io.pipelogiq.sdk.core.builders;

import com.fasterxml.jackson.databind.node.ObjectNode;
import io.pipelogiq.sdk.core.Json;
import io.pipelogiq.sdk.core.client.Backoff;
import java.time.Duration;
import java.util.*;

/** Optional server execution policy. Unset fields retain server defaults. */
public final class StageOptions {
  private final ObjectNode values = Json.object();

  public StageOptions runNextIfFailed(boolean v) {
    values.put("runNextIfFailed", v);
    return this;
  }

  public StageOptions retryInterval(int seconds) {
    values.put("retryInterval", nonNegative(seconds));
    return this;
  }

  public StageOptions retryInterval(Duration v) {
    return retryInterval(seconds(v));
  }

  public StageOptions timeOut(int seconds) {
    if (seconds < 1) throw new IllegalArgumentException("Timeout must be positive");
    values.put("timeOut", seconds);
    return this;
  }

  public StageOptions timeout(Duration v) {
    return timeOut(seconds(v));
  }

  public StageOptions maxRetries(int v) {
    values.put("maxRetries", nonNegative(v));
    return this;
  }

  public StageOptions retryOnErrorCodes(String... v) {
    values.set("retryOnErrorCodes", Json.value(Arrays.asList(v)));
    return this;
  }

  public StageOptions backoff(String v) {
    if (!List.of("fixed", "linear", "exponential").contains(v))
      throw new IllegalArgumentException("Unknown backoff");
    values.put("backoff", v);
    return this;
  }

  public StageOptions backoff(Backoff value) {
    return backoff(Objects.requireNonNull(value).wireValue());
  }

  public StageOptions maxRetryInterval(int v) {
    values.put("maxRetryInterval", nonNegative(v));
    return this;
  }

  public StageOptions maxRetryInterval(Duration value) {
    return maxRetryInterval(seconds(value));
  }

  public StageOptions jitter(boolean v) {
    values.put("jitter", v);
    return this;
  }

  public StageOptions dependsOn(String... v) {
    values.set("dependsOn", Json.value(Arrays.asList(v)));
    return this;
  }

  public StageOptions runInParallelWith(String... v) {
    values.set("runInParallelWith", Json.value(Arrays.asList(v)));
    return this;
  }

  public StageOptions failIfOutputEmpty(boolean v) {
    values.put("failIfOutputEmpty", v);
    return this;
  }

  public StageOptions notifyOnFailure(boolean v) {
    values.put("notifyOnFailure", v);
    return this;
  }

  public StageOptions runAsUser(String v) {
    values.put("runAsUser", Objects.requireNonNull(v));
    return this;
  }

  public ObjectNode build() {
    return values.deepCopy();
  }

  private static int nonNegative(int v) {
    if (v < 0) throw new IllegalArgumentException("Value must not be negative");
    return v;
  }

  private static int seconds(Duration v) {
    if (v == null || v.isNegative() || v.getNano() != 0 || v.getSeconds() > Integer.MAX_VALUE)
      throw new IllegalArgumentException("Expected whole seconds within Int32 range");
    return (int) v.getSeconds();
  }
}
