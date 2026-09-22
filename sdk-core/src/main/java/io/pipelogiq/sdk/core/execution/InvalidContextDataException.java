package io.pipelogiq.sdk.core.execution;

/** Present context data cannot be read as the requested type; the worker reports VALIDATION_ERROR. */
public final class InvalidContextDataException extends RuntimeException {
  public InvalidContextDataException(Throwable cause) {
    super("Stage context data does not match the required type.", cause);
  }
}
