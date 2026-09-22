package io.pipelogiq.sdk.agent;

import io.pipelogiq.sdk.core.Json;
import java.util.Map;

/** Override only the events you need; compatible with all existing lifecycle registration APIs. */
public interface TypedLifecycleObserver extends LifecycleObserver {
  default void onToolExecuted(AgentLifecycleEvents.ToolExecuted event) throws Exception {}

  default void onApprovalRequested(AgentLifecycleEvents.ApprovalRequested event) throws Exception {}

  default void onSessionCompleted(AgentLifecycleEvents.SessionCompleted event) throws Exception {}

  default void onBudgetExceeded(AgentLifecycleEvents.BudgetExceeded event) throws Exception {}

  default void onCriticReviewed(AgentLifecycleEvents.CriticReviewed event) throws Exception {}

  @Override
  default void onEvent(String name, Map<String, Object> details) throws Exception {
    switch (name) {
      case "tool_executed" ->
          onToolExecuted(
              Json.MAPPER.convertValue(details, AgentLifecycleEvents.ToolExecuted.class));
      case "approval_requested" ->
          onApprovalRequested(
              Json.MAPPER.convertValue(details, AgentLifecycleEvents.ApprovalRequested.class));
      case "session_completed" ->
          onSessionCompleted(
              Json.MAPPER.convertValue(details, AgentLifecycleEvents.SessionCompleted.class));
      case "budget_exceeded" ->
          onBudgetExceeded(
              Json.MAPPER.convertValue(details, AgentLifecycleEvents.BudgetExceeded.class));
      case "critic_reviewed" ->
          onCriticReviewed(
              Json.MAPPER.convertValue(details, AgentLifecycleEvents.CriticReviewed.class));
      default -> {
        /* Forward-compatible unknown event. */
      }
    }
  }
}
