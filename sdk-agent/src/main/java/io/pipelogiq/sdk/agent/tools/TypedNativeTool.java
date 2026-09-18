package io.pipelogiq.sdk.agent.tools;

import io.pipelogiq.sdk.core.Json;
import io.pipelogiq.sdk.core.execution.StageContext;
import java.util.Map;
import java.util.Objects;

/** Native tool with record/POJO input, equivalent to .NET AgentToolHandlerBase. */
public abstract class TypedNativeTool<T> implements NativeTool {
  private final Class<T> inputType;

  protected TypedNativeTool(Class<T> inputType) {
    this.inputType = Objects.requireNonNull(inputType);
  }

  @Override
  public final Output execute(Map<String, Object> parameters, StageContext context)
      throws Exception {
    context.throwIfCancelled();
    T input;
    try {
      input = Json.MAPPER.convertValue(parameters, inputType);
      if (input == null) throw new IllegalArgumentException("Parameters produced null input");
    } catch (IllegalArgumentException exception) {
      return Output.failure("Parameter deserialization failed: " + exception.getMessage());
    }
    return executeTyped(input, context);
  }

  protected abstract Output executeTyped(T input, StageContext context) throws Exception;
}
