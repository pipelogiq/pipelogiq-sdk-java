package io.pipelogiq.sdk.core.execution;

/** A handler invocation. Use {@code Void.class} for a handler with no input. */
@FunctionalInterface
public interface StageHandler<T> {
  StageResult execute(T input, StageContext context) throws Exception;
}
