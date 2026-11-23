package io.pipelogiq.sdk.agent.tools;

import io.pipelogiq.sdk.core.execution.StageContext;

/**
 * Worker-owned state filter for tool discovery and scheduling. Unlike execution policy, this
 * callback never receives fabricated parameters. Keep it side-effect-free; it may run repeatedly.
 */
@FunctionalInterface
public interface ToolAvailability {
  boolean isAvailable(ToolDefinition tool, StageContext context) throws Exception;
}
