package io.pipelogiq.sdk.agent;

import io.pipelogiq.sdk.agent.model.*;
import io.pipelogiq.sdk.agent.tools.ToolDefinition;
import io.pipelogiq.sdk.core.execution.StageContext;
import java.util.List;

public interface Planner {
  Plan plan(Request request) throws Exception;

  Decision think(Request request) throws Exception;

  TextResult synthesize(Request request) throws Exception;

  record Request(
      String message,
      List<ConversationTurn> history,
      List<ToolDefinition> tools,
      List<ToolResult> results,
      String systemPrompt,
      List<Attachment> attachments,
      boolean requireConfirmation,
      StageContext context) {
    public Request {
      history = history == null ? List.of() : List.copyOf(history);
      tools = tools == null ? List.of() : List.copyOf(tools);
      results = results == null ? List.of() : List.copyOf(results);
      attachments = attachments == null ? List.of() : List.copyOf(attachments);
    }

    public Request(String message) {
      this(message, List.of(), List.of(), List.of(), null, List.of(), false, null);
    }
  }
}
