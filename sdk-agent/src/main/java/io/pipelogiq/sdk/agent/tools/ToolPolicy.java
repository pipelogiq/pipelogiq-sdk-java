package io.pipelogiq.sdk.agent.tools;

import io.pipelogiq.sdk.core.execution.StageContext;
import java.util.Map;

@FunctionalInterface
public interface ToolPolicy {
  boolean canExecute(ToolDefinition tool, Map<String, Object> parameters, StageContext context)
      throws Exception;
}
