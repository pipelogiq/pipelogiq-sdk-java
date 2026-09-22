package io.pipelogiq.sdk.core.execution;

/** A typed handler invocation. Use {@link NoInputStageHandler} when only context is needed. */
@FunctionalInterface
public interface StageHandler<T> {
  StageResult execute(T input, StageContext context) throws Exception;
}
