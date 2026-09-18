package io.pipelogiq.sdk.core.api;

import java.time.Duration;

/**
 * Non-success HTTP response. Raw body is available explicitly, never included in logs by default.
 */
public final class ApiException extends RuntimeException {
  private final int statusCode;
  private final String body;
  private final Duration retryAfter;

  public ApiException(int statusCode, String body, Duration retryAfter) {
    super("Pipelogiq API returned HTTP " + statusCode);
    this.statusCode = statusCode;
    this.body = body;
    this.retryAfter = retryAfter;
  }

  public int statusCode() {
    return statusCode;
  }

  public String body() {
    return body;
  }

  public Duration retryAfter() {
    return retryAfter;
  }
}
