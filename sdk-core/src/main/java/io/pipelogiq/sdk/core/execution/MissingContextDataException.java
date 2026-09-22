package io.pipelogiq.sdk.core.execution;

/** Required context data is absent or null; the worker reports MISSING_REQUIRED_DATA. */
public final class MissingContextDataException extends RuntimeException {
  public MissingContextDataException() {
    super("Required stage context data is missing.");
  }
}
