package io.pipelogiq.sdk.core.execution;

/** Opens fresh resources for one invocation. A failed open must release its partial resources. */
@FunctionalInterface
public interface StageScopeFactory<T> {
  StageScope<T> open() throws Exception;
}
