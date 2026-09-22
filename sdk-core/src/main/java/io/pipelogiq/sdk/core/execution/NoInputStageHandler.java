package io.pipelogiq.sdk.core.execution;

/** A stage that reads execution context without requiring an input payload. */
@FunctionalInterface
public interface NoInputStageHandler extends StageHandler<Void> {
  StageResult execute(StageContext context) throws Exception;

  @Override
  default StageResult execute(Void input, StageContext context) throws Exception {
    return execute(context);
  }
}
