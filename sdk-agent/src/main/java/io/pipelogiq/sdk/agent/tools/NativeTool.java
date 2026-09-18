package io.pipelogiq.sdk.agent.tools;

import io.pipelogiq.sdk.core.execution.StageContext;
import java.util.Map;

@FunctionalInterface
public interface NativeTool {
  Output execute(Map<String, Object> parameters, StageContext context) throws Exception;

  record Output(boolean isSuccess, String output, String errorMessage) {
    public static Output success(Object value) {
      return new Output(
          true,
          value instanceof String ? (String) value : io.pipelogiq.sdk.core.Json.write(value),
          null);
    }

    public static Output failure(String message) {
      return new Output(false, null, message);
    }
  }
}
