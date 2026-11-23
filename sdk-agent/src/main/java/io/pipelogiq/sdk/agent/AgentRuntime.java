package io.pipelogiq.sdk.agent;

import static io.pipelogiq.sdk.agent.AgentConstants.*;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.pipelogiq.sdk.agent.llm.*;
import io.pipelogiq.sdk.agent.model.*;
import io.pipelogiq.sdk.agent.store.*;
import io.pipelogiq.sdk.agent.tools.*;
import io.pipelogiq.sdk.core.Json;
import io.pipelogiq.sdk.core.diagnostics.DiagnosticSanitizer;
import io.pipelogiq.sdk.core.execution.*;
import java.math.BigDecimal;
import java.util.*;
import java.util.concurrent.CancellationException;

/**
 * Six durable stages implementing plan/execute and ReAct, with server-owned transactional append.
 */
public final class AgentRuntime {
  private static final ThreadLocal<Usage> LAST_USAGE = new ThreadLocal<>();
  private static final System.Logger DIAGNOSTICS = System.getLogger("io.pipelogiq.sdk.diagnostics");
  private final AgentOptions options;
  private final Planner planner;
  private final ToolRegistry tools;
  private final ToolExecutor executor;
  private AgentSessionStore sessions = new InMemorySessionStore();
  private AgentMemoryStore memory = new InMemoryMemoryStore();
  private NotificationRouter notifications;
  private Critic critic;
  private LifecycleObserver observer;
  private ToolAvailability toolAvailability;

  public AgentRuntime(AgentOptions options, Planner planner, ToolRegistry tools) {
    this.options = options.validate();
    this.planner = Objects.requireNonNull(planner);
    this.tools = Objects.requireNonNull(tools);
    executor = new ToolExecutor(options, tools);
    if (planner instanceof Critic c) critic = c;
  }

  public AgentRuntime(AgentOptions options, ToolRegistry tools) {
    this(options, new LlmPlanner(options), tools);
  }

  /** Creates a framework-independent runtime with in-memory sessions and memory by default. */
  public static AgentRuntimeBuilder builder() {
    return new AgentRuntimeBuilder();
  }

  /** The configured store is caller-owned; use it to inspect or clear conversation history. */
  public AgentSessionStore sessions() {
    return sessions;
  }

  /** The configured store is caller-owned; applications and tools may record memories here. */
  public AgentMemoryStore memory() {
    return memory;
  }

  public AgentRuntime sessions(AgentSessionStore value) {
    sessions = value;
    return this;
  }

  /** Explicitly disables cross-pipeline history while keeping per-run context and memory. */
  public AgentRuntime withoutSessionHistory() {
    sessions = null;
    return this;
  }

  public AgentRuntime memory(AgentMemoryStore value) {
    memory = value;
    return this;
  }

  public AgentRuntime notifications(NotificationRouter value) {
    notifications = value;
    return this;
  }

  /** Adds a channel while preserving other configured routes. Configure before starting workers. */
  public AgentRuntime notificationChannel(String name, NotificationChannel value) {
    if (notifications == null) notifications = new NotificationRouter();
    notifications.register(name, value);
    return this;
  }

  public AgentRuntime critic(Critic value) {
    critic = value;
    return this;
  }

  public AgentRuntime policy(ToolPolicy value) {
    executor.policy(value);
    return this;
  }

  /** Filters tool discovery and checks current availability again before execution. */
  public AgentRuntime toolAvailability(ToolAvailability value) {
    toolAvailability = Objects.requireNonNull(value);
    return this;
  }

  public AgentRuntime observer(LifecycleObserver value) {
    observer = value;
    return this;
  }

  public HandlerRegistry registerHandlers(HandlerRegistry registry) {
    registry.register(
        ORCHESTRATOR_HANDLER_NAME,
        OrchestratorInput.class,
        () -> (input, ctx) -> guard(ctx, "plan", () -> orchestrate(input, ctx)));
    registry.register(
        THINK_HANDLER_NAME,
        Void.class,
        () -> (input, ctx) -> guard(ctx, "think", () -> think(ctx)));
    registry.register(TOOL_HANDLER_NAME, JsonNode.class, () -> (input, ctx) -> tool(input, ctx));
    registry.register(
        CONFIRMATION_HANDLER_NAME, JsonNode.class, () -> (input, ctx) -> confirmation(input, ctx));
    registry.register(
        RESPONDER_HANDLER_NAME,
        Void.class,
        () -> (input, ctx) -> guard(ctx, "synthesize", () -> respond(ctx)));
    registry.register(
        CRITIC_HANDLER_NAME,
        Void.class,
        () -> (input, ctx) -> guard(ctx, "critic", () -> review(ctx)));
    return registry;
  }

  @FunctionalInterface
  private interface Execution {
    StageResult run() throws Exception;
  }

  private StageResult guard(StageContext context, String operation, Execution execute)
      throws Exception {
    context.throwIfCancelled();
    LAST_USAGE.remove();
    int before = integer(context, SESSION_LLM_CALL_COUNT);
    try {
      StageResult result;
      try {
        result = execute.run();
      } catch (LlmException ex) {
        diagnostic(context, operation,
            ex.rateLimited() ? "RATE_LIMIT_EXCEEDED" : ex.invalidRequest() ? "LLM_INVALID_REQUEST" : "UPSTREAM_ERROR",
            "PROVIDER_HTTP_ERROR", ex);
        if (ex.rateLimited()) result = StageResult.rateLimitExceeded(ex.getMessage());
        else if (ex.invalidRequest())
          result = StageResult.terminalError(ex.getMessage(), "LLM_INVALID_REQUEST");
        else result = StageResult.upstreamError(ex.getMessage());
      } catch (IllegalArgumentException ex) {
        // Recognize the planner's format diagnostics; retain only sanitized, explicit metadata.
        String reason = responseFormatReason(ex);
        if (reason == null) throw ex;
        context.put(RESPONSE_FORMAT_ERROR, reason);
        if ("think".equals(operation))
          context.put(THINK_STEP_COUNT, integer(context, THINK_STEP_COUNT) + 1);
        if (ex instanceof LlmFormatException format) recordUsage(context, format.tokenUsage());
        diagnostic(context, operation, "LLM_RESPONSE_FORMAT_ERROR", reason, ex);
        result = recoverFormatError(context, operation, reason);
      }
      return result.result(
          Json.write(
              new StageOutput(
                  result.result(),
                  integer(context, SESSION_LLM_CALL_COUNT) > before ? operation : null,
                  LAST_USAGE.get(),
                  Json.value(context.get(SESSION_USAGE_SUMMARY)))));
    } finally {
      LAST_USAGE.remove();
    }
  }

  private StageResult recoverFormatError(StageContext context, String operation, String reason)
      throws Exception {
    int retries = integer(context, RESPONSE_FORMAT_RETRY_COUNT);
    if ("think".equals(operation) && retries < options.maxResponseFormatRetries
        && integer(context, THINK_STEP_COUNT) < options.maxThinkSteps) {
      context.put(RESPONSE_FORMAT_RETRY_COUNT, retries + 1);
      var history = list(context, CONVERSATION_HISTORY, ConversationTurn.class);
      history.add(new ConversationTurn("format_feedback", null,
          "The previous response was rejected (" + reason + "). No action was executed. "
              + "Choose exactly one currently available tool using a native tool call, or return "
              + "a JSON object with action call_tool, need_confirmation, or done. "
              + "For call_tool include tool and object params; for done include answer. "
              + "Do not repeat completed work or invent other actions.", null));
      context.put(CONVERSATION_HISTORY, history);
      event(context, "response_format_retry", Map.of("reason", reason, "retryCount", retries + 1,
          "retryLimit", options.maxResponseFormatRetries, "thinkStep", integer(context, THINK_STEP_COUNT),
          "allowedActions", List.of("call_tool", "need_confirmation", "done")));
      return StageResult.success("Model response rejected; format repair scheduled").append(thinkStage());
    }
    return stop(context, "LLM_RESPONSE_FORMAT_ERROR", "Model response format was invalid: " + reason);
  }

  private static String responseFormatReason(IllegalArgumentException error) {
    String message = error.getMessage();
    if (message == null) return null;
    if (message.startsWith("Unknown model decision: ")) return "UNKNOWN_ACTION";
    if (message.startsWith("Unexpected tool call from ")) return "UNEXPECTED_TOOL_CALL";
    return switch (message) {
      case "Malformed model decision JSON", "Strict model decision must be a JSON object",
          "Malformed model tool arguments", "Malformed provider response JSON",
          "Done decision requires a textual answer", "Confirmation decision requires mutations" -> "MALFORMED_DECISION";
      case "Multiple tool calls in a single Think response" -> "MULTIPLE_TOOL_CALLS";
      case "Model decision is missing an action" -> "MISSING_ACTION";
      case "Unregistered tool in model decision shorthand" -> "UNREGISTERED_TOOL";
      case "Invalid model tool call" -> "INVALID_TOOL_CALL";
      case "Missing tool name" -> "MISSING_TOOL_NAME";
      case "Tool params must be object" -> "INVALID_TOOL_ARGUMENTS";
      case "Missing model message", "Missing Anthropic content" -> "MISSING_MESSAGE";
      case "Empty model response" -> "EMPTY_RESPONSE";
      case "Critic did not return JSON", "Invalid critic decision" -> "INVALID_CRITIC_RESPONSE";
      default -> null;
    };
  }

  private static void diagnostic(
      StageContext context, String operation, String errorCode, String reason, Exception error) {
    ObjectNode event = Json.object()
        .put("timestamp", java.time.Instant.now().toString())
        .put("event", "agent.error")
        .put("operation", operation)
        .put("traceId", safeIdentifier(context.traceId())).put("spanId", safeIdentifier(context.spanId()))
        .put("pipelineId", context.pipelineId()).put("stageId", context.stageId())
        .put("executionId", safeIdentifier(context.executionId())).put("attempt", context.attempt())
        .put("errorCode", errorCode).put("reason", reason)
        .put("errorType", error.getClass().getName());
    DiagnosticSanitizer.exception(event, error);
    var causes = event.putArray("causeTypes");
    var frames = event.putArray("stackFrames");
    Set<Throwable> seen = Collections.newSetFromMap(new IdentityHashMap<>());
    Throwable cause = error;
    for (int depth = 0; cause != null && depth < 6 && seen.add(cause); depth++) {
      causes.add(cause.getClass().getName());
      StackTraceElement[] stack = cause.getStackTrace();
      for (int index = 0; index < Math.min(8, stack.length); index++) {
        StackTraceElement frame = stack[index];
        frames.addObject().put("cause", depth).put("class", frame.getClassName())
            .put("method", frame.getMethodName()).put("line", frame.getLineNumber());
      }
      if (cause instanceof LlmException llm) event.put("httpStatus", llm.statusCode());
      cause = cause.getCause();
    }
    if (cause != null) event.put("causeChainTruncated", true);
    String json = Json.write(event);
    context.logError(json);
    try {
      DIAGNOSTICS.log(System.Logger.Level.ERROR, json);
    } catch (RuntimeException ignored) {
      // Logging must not change the agent's outcome or retry behavior.
    }
  }

  private static String safeIdentifier(String value) {
    return value != null && value.matches("[A-Za-z0-9_.$:+-]{1,160}") ? value : null;
  }

  public StageResult orchestrate(OrchestratorInput input, StageContext c) throws Exception {
    c.put(ORIGINAL_MESSAGE, input.message())
        .put(SESSION_ID, Objects.toString(input.sessionId(), ""))
        .put(USER_ID, Objects.toString(input.userId(), ""))
        .put(TOOL_RESULTS, List.of());
    if (input.replyTo() != null) c.put(REPLY_TARGET, input.replyTo());
    if (!input.attachments().isEmpty()) c.put(ATTACHMENTS, input.attachments());
    if (input.runOverrides() != null) {
      c.put(RUN_OVERRIDES, input.runOverrides());
      c.put(CRITIC_MODE, input.runOverrides().criticMode());
    }
    if (options.useReActMode) {
      c.put(CONVERSATION_HISTORY, List.of()).put(THINK_STEP_COUNT, 0);
      return StageResult.success("Agent ReAct started").append(thinkStage());
    }
    if (budgetExceeded(c))
      return stop(c, "BUDGET_EXCEEDED", "The token or cost budget for this run was reached.");
    Plan plan = planner.plan(request(c));
    recordUsage(c, plan.tokenUsage());
    StageResult result =
        StageResult.success("Agent plan contains " + plan.toolCalls().size() + " tool calls");
    var pending = new ArrayList<ToolCall>();
    for (ToolCall call : plan.toolCalls()) {
      if (mutating(call.tool())) pending.add(call);
      else {
        flushMutations(result, pending);
        result.append(toolStage(call));
      }
    }
    flushMutations(result, pending);
    if (plan.directAnswer() != null) c.put("agent:directAnswer", plan.directAnswer());
    return result.append(responderStage());
  }

  private void flushMutations(StageResult result, List<ToolCall> pending) {
    if (pending.isEmpty()) return;
    if (options.requireConfirmationForMutations) result.append(confirmationStage(pending));
    pending.forEach(call -> result.append(toolStage(call)));
    pending.clear();
  }

  public StageResult think(StageContext c) throws Exception {
    c.throwIfCancelled();
    if (hasFollowups(c)) return StageResult.success("Follow-up stages already appended");
    int step = integer(c, THINK_STEP_COUNT) + 1;
    var history = list(c, CONVERSATION_HISTORY, ConversationTurn.class);
    if (step == 1 && history.isEmpty()) {
      if (sessions != null && !string(c, SESSION_ID).isEmpty()) {
        List<ConversationTurn> saved = sessions.load(string(c, SESSION_ID));
        if (saved != null && !saved.isEmpty())
          history.addAll(saved.subList(
              Math.max(0, saved.size() - options.maxSessionHistoryTurns), saved.size()));
      }
      history.add(new ConversationTurn("user_message", null, string(c, ORIGINAL_MESSAGE), null));
      c.put(CONVERSATION_HISTORY, history);
    }
    Boolean approved = c.get(APPROVAL_DECISION, Boolean.class);
    if (approved != null && !bool(c, APPROVAL_DECISION_CONSUMED)) {
      c.put(APPROVAL_DECISION_CONSUMED, true);
      history.add(
          new ConversationTurn(
              "confirmation_result", null, approved ? "User approved" : "User rejected", approved));
      c.put(CONVERSATION_HISTORY, history);
      if (!approved) {
        c.put(
            "agent:directAnswer",
            Objects.toString(c.get(REJECTION_REASON), "The action was cancelled by the user."));
        return withResponder(c, "Confirmation rejected");
      }
      c.put(APPROVED_MUTATIONS, list(c, PENDING_APPROVAL_MUTATIONS, ToolCall.class));
    }
    var approvedCalls = list(c, APPROVED_MUTATIONS, ToolCall.class);
    if (!approvedCalls.isEmpty()) {
      ToolCall next = approvedCalls.remove(0);
      c.put(APPROVED_MUTATIONS, approvedCalls);
      // Approved calls are executed exactly as reviewed, without asking the model to regenerate
      // parameters.
      return schedule(c, Decision.call(next), !approvedCalls.isEmpty());
    }
    if (step > options.maxThinkSteps) {
      c.put(
          "agent:directAnswer",
          "Agent reached the maximum number of reasoning steps (" + options.maxThinkSteps + ").");
      return withResponder(c, "Think limit reached");
    }
    for (var entry : c.snapshot().entrySet())
      if (entry.getKey().startsWith(TOOL_FAILURE_COUNT_PREFIX)
          && integer(c, entry.getKey()) >= options.maxConsecutiveToolFailures)
        return stop(c, "TOOL_LOOP", "A tool failed repeatedly; the agent stopped.");
    if (budgetExceeded(c))
      return stop(c, "BUDGET_EXCEEDED", "The token or cost budget for this run was reached.");
    progress(
        c,
        options.thinkingMessages.isEmpty()
            ? options.thinkingMessage + (options.showStepNumber ? " (step " + step + ")" : "")
            : options.thinkingMessages.get((step - 1) % options.thinkingMessages.size()));
    Decision decision = planner.think(request(c));
    c.throwIfCancelled();
    c.put(THINK_STEP_COUNT, step);
    c.remove(RESPONSE_FORMAT_ERROR);
    recordUsage(c, decision.tokenUsage());
    if ("call_tool".equals(decision.action())
        && decision.toolCall() != null
        && options.requireConfirmationForMutations
        && mutating(decision.toolCall().tool()))
      decision = Decision.confirm(List.of(decision.toolCall()));
    StageResult unavailable = rejectUnavailable(c, decision);
    if (unavailable != null) return unavailable;
    if (shouldReview(c, decision)) {
      c.put(PENDING_PROPOSAL, decision);
      return StageResult.success("Proposal sent to critic").append(criticStage());
    }
    return schedule(c, decision, true);
  }

  private StageResult schedule(StageContext c, Decision decision, boolean continueThinking)
      throws Exception {
    StageResult unavailable = rejectUnavailable(c, decision);
    if (unavailable != null) return unavailable;
    var history = list(c, CONVERSATION_HISTORY, ConversationTurn.class);
    switch (normalizeAction(decision.action())) {
      case "call_tool" -> {
        ToolCall call = Objects.requireNonNull(decision.toolCall(), "Tool call is required");
        history.add(
            new ConversationTurn(
                "tool_call",
                call.tool(),
                decision.rawDecisionJson() == null ? Json.write(call) : decision.rawDecisionJson(),
                null));
        c.put(CONVERSATION_HISTORY, history);
        ToolDefinition definition = tools.find(call.tool());
        String message = definition == null ? null : definition.progressMessage;
        if (message == null) message = options.toolCallMessages.get(call.tool());
        if (message == null && options.toolCallMessage != null)
          message = options.toolCallMessage + (options.showToolName ? " " + call.tool() : "");
        progress(c, message);
        return StageResult.success("Tool scheduled: " + call.tool())
            .append(toolStage(call))
            .append(continueThinking ? thinkStage() : responderStage());
      }
      case "need_confirmation" -> {
        if (decision.mutationsToConfirm().isEmpty())
          return StageResult.validationError("Confirmation contains no proposed actions");
        history.add(
            new ConversationTurn(
                "confirmation_requested",
                null,
                decision.rawDecisionJson() == null
                    ? Json.write(decision)
                    : decision.rawDecisionJson(),
                null));
        c.put(CONVERSATION_HISTORY, history)
            .put(PENDING_APPROVAL_MUTATIONS, decision.mutationsToConfirm())
            .put(APPROVAL_DECISION_CONSUMED, false);
        return StageResult.success("Confirmation scheduled")
            .append(confirmationStage(decision.mutationsToConfirm()))
            .append(thinkStage());
      }
      case "done" -> {
        if (decision.finalAnswer() != null) c.put("agent:directAnswer", decision.finalAnswer());
        return withResponder(c, "Reasoning complete");
      }
      default -> {
        return StageResult.validationError("Unknown agent decision: " + decision.action());
      }
    }
  }

  public StageResult confirmation(JsonNode input, StageContext c) throws Exception {
    var pending = parseList(field(input, "pendingMutations"), ToolCall.class);
    if (pending.isEmpty()) return StageResult.validationError("Confirmation requires mutations");
    c.put(PENDING_APPROVAL_MUTATIONS, pending).put(APPROVAL_DECISION_CONSUMED, false);
    StringBuilder description = new StringBuilder("I am about to make the following changes:\n");
    for (var call : pending)
      description.append(call.tool()).append("(").append(Json.write(call.params())).append(")\n");
    description.append("Do you want to proceed?");
    Notification notification =
        new Notification(
            "confirmation_required",
            description.toString(),
            c.stageId(),
            c.pipelineId(),
            Map.of("pendingMutations", pending.size()));
    try {
      if (notifications == null) throw new IllegalStateException("Notification router unavailable");
      notifications.send(c, notification);
    } catch (CancellationException | InterruptedException ex) {
      throw ex;
    } catch (Exception ex) {
      c.put(PENDING_NOTIFICATION, notification);
      return StageResult.failure("Unable to deliver confirmation request: " + ex.getMessage());
    }
    event(
        c,
        "approval_requested",
        Map.of(
            "stageId",
            c.stageId(),
            "pipelineId",
            c.pipelineId(),
            "sessionId",
            string(c, SESSION_ID),
            "description",
            description.toString(),
            "occurredAt",
            java.time.Instant.now().toString()));
    return StageResult.waitingForApproval("Waiting for user confirmation");
  }

  public StageResult tool(JsonNode input, StageContext c) throws Exception {
    c.throwIfCancelled();
    String name = field(input, "toolName").asText(field(input, "tool").asText());
    String key = field(input, "resultKey").asText(name);
    @SuppressWarnings("unchecked")
    Map<String, Object> params =
        field(input, "params").isMissingNode()
            ? Map.of()
            : Json.MAPPER.convertValue(field(input, "params"), Map.class);
    ToolCall call = new ToolCall(name, params, key);
    ToolResult result;
    try {
      // A rejected approval must never execute a queued mutation, even with manually driven stages.
      if (!available(name, c))
        result = new ToolResult(name, key, "Tool is unavailable in the current state", 403, false, mutating(name));
      else if (mutating(name)
          && options.requireConfirmationForMutations
          && Boolean.FALSE.equals(c.get(APPROVAL_DECISION, Boolean.class)))
        result = new ToolResult(name, key, "Action rejected by user", 403, false, true);
      else result = executor.execute(call, c);
    } catch (CancellationException | InterruptedException ex) {
      throw ex;
    } catch (Exception ex) {
      diagnostic(c, "tool", "TOOL_EXECUTION_ERROR", "TOOL_EXCEPTION", ex);
      result =
          new ToolResult(
              name, key, "Tool execution error: " + ex.getMessage(), 500, false, mutating(name));
    }
    c.put("agent:result:" + key, Objects.toString(result.responseBody(), ""));
    String failure = TOOL_FAILURE_COUNT_PREFIX + name;
    c.put(failure, result.isSuccess() ? 0 : integer(c, failure) + 1);
    var results = list(c, TOOL_RESULTS, ToolResult.class);
    results.add(result);
    c.put(TOOL_RESULTS, results);
    var history = list(c, CONVERSATION_HISTORY, ConversationTurn.class);
    history.add(new ConversationTurn("tool_result", name, result.responseBody(), null));
    c.put(CONVERSATION_HISTORY, history);
    event(
        c,
        "tool_executed",
        Map.of(
            "toolName",
            name,
            "isSuccess",
            result.isSuccess(),
            "isMutating",
            result.isMutating(),
            "httpStatusCode",
            result.statusCode(),
            "sessionId",
            string(c, SESSION_ID),
            "responseSummary",
            truncate(Objects.toString(result.responseBody(), ""), 200),
            "occurredAt",
            java.time.Instant.now().toString()));
    return StageResult.success(
        result.isSuccess()
            ? "Tool completed: " + name
            : "Tool error recorded for model recovery: " + name);
  }

  public StageResult review(StageContext c) throws Exception {
    if (hasFollowups(c)) return StageResult.success("Follow-up stages already appended");
    Decision proposal = c.get(PENDING_PROPOSAL, Decision.class);
    if (proposal == null) return StageResult.success("No pending proposal").append(thinkStage());
    if (budgetExceeded(c))
      return stop(c, "BUDGET_EXCEEDED", "The token or cost budget for this run was reached.");
    CriticVerdict verdict;
    boolean reviewed = false;
    try {
      if (critic == null) throw new IllegalStateException("Critic unavailable");
      verdict = critic.review(request(c), proposal);
      if (verdict == null) throw new IllegalArgumentException("Critic returned no verdict");
      reviewed = true;
    } catch (CancellationException | InterruptedException ex) {
      throw ex;
    } catch (LlmException ex) {
      if (ex.rateLimited()) throw ex;
      diagnostic(c, "critic", "CRITIC_UNAVAILABLE", "PROVIDER_HTTP_ERROR", ex);
      if (!options.criticFailOpen)
        return stop(
            c,
            "CRITIC_UNAVAILABLE",
            "The reviewer is unavailable; no proposed action was executed.");
      verdict = CriticVerdict.approve();
    } catch (Exception ex) {
      if (ex instanceof LlmFormatException format) recordUsage(c, format.tokenUsage());
      diagnostic(c, "critic", "CRITIC_UNAVAILABLE", "CRITIC_EXCEPTION", ex);
      if (!options.criticFailOpen)
        return stop(c, "CRITIC_UNAVAILABLE", "The review failed; no proposed action was executed.");
      verdict = CriticVerdict.approve();
    }
    if (reviewed) recordUsage(c, verdict.tokenUsage());
    event(
        c,
        "critic_reviewed",
        Map.of(
            "approved",
            verdict.approved(),
            "feedback",
            Objects.toString(verdict.feedback(), ""),
            "sessionId", string(c, SESSION_ID),
            "proposedAction", Objects.toString(DiagnosticSanitizer.identifier(proposal.action()), ""),
            "toolName", proposal.toolCall() == null ? ""
                : Objects.toString(DiagnosticSanitizer.identifier(proposal.toolCall().tool()), "")));
    int rejected = integer(c, CRITIC_REJECTION_COUNT) + 1;
    if (verdict.approved() || rejected > options.maxCriticRejections && options.criticFailOpen) {
      c.remove(PENDING_PROPOSAL).remove(LAST_CRITIC_FEEDBACK).put(CRITIC_REJECTION_COUNT, 0);
      return schedule(c, proposal, true);
    }
    if (rejected > options.maxCriticRejections)
      return stop(
          c,
          "CRITIC_REJECTED",
          "The reviewer rejected the proposal; no proposed action was executed. "
              + Objects.toString(DiagnosticSanitizer.message(verdict.feedback()), "No feedback supplied."));
    c.put(CRITIC_REJECTION_COUNT, rejected)
        .put(LAST_CRITIC_FEEDBACK, Objects.toString(verdict.feedback(), ""))
        .remove(PENDING_PROPOSAL);
    var history = list(c, CONVERSATION_HISTORY, ConversationTurn.class);
    history.add(new ConversationTurn("critic_feedback", null, Json.write(Map.of(
        "approved", false, "feedback", Objects.toString(verdict.feedback(), ""),
        "concerns", verdict.concerns(), "proposedAction", Objects.toString(proposal.action(), ""),
        "toolName", proposal.toolCall() == null ? "" : proposal.toolCall().tool())), null));
    c.put(CONVERSATION_HISTORY, history);
    return StageResult.success("Critic requested revision").append(thinkStage());
  }

  public StageResult respond(StageContext c) throws Exception {
    boolean over = budgetExceeded(c);
    String answer = c.get("agent:directAnswer", String.class);
    if (answer == null || answer.isBlank()) {
      if (over) {
        answer = "The token or cost budget for this run was reached.";
        c.put(TERMINAL_FAILURE, true).put(TERMINAL_FAILURE_CODE, "BUDGET_EXCEEDED");
      } else if (!list(c, TOOL_RESULTS, ToolResult.class).isEmpty()) {
        TextResult response = planner.synthesize(request(c));
        answer = response.text();
        recordUsage(c, response.tokenUsage());
      } else answer = "The request has been processed.";
    }
    c.put(FINAL_RESPONSE, answer);
    Notification notification =
        new Notification("response", answer, null, c.pipelineId(), Map.of());
    if (notifications != null)
      try {
        notifications.send(c, notification);
      } catch (CancellationException | InterruptedException ex) {
        throw ex;
      } catch (Exception ex) {
        c.put(PENDING_NOTIFICATION, notification);
        c.logWarning("Response delivery failed; retained in agent:finalResponse");
      }
    var history = list(c, CONVERSATION_HISTORY, ConversationTurn.class);
    if (history.isEmpty() || !"user_message".equals(history.get(0).type()))
      history.add(0, new ConversationTurn("user_message", null, string(c, ORIGINAL_MESSAGE), null));
    history.add(new ConversationTurn("assistant_response", null, answer, null));
    if (sessions != null && !string(c, SESSION_ID).isEmpty())
      sessions.save(string(c, SESSION_ID), history);
    event(
        c,
        "session_completed",
        Map.of(
            "sessionId",
            string(c, SESSION_ID),
            "toolCallCount",
            list(c, TOOL_RESULTS, ToolResult.class).size(),
            "estimatedCostUsd",
            decimal(c, SESSION_ESTIMATED_COST_USD),
            "originalMessage",
            string(c, ORIGINAL_MESSAGE),
            "finalResponse",
            truncate(answer, 500),
            "occurredAt",
            java.time.Instant.now().toString()));
    return bool(c, TERMINAL_FAILURE)
        ? StageResult.terminalError(
            answer, Objects.toString(c.get(TERMINAL_FAILURE_CODE), "AGENT_TERMINAL_FAILURE"))
        : StageResult.success(answer);
  }

  private Planner.Request request(StageContext c) throws Exception {
    String prompt = Objects.toString(options.systemPrompt, "");
    for (var entry : options.contextInjectionKeys.entrySet())
      if (c.get(entry.getKey()) != null)
        prompt += "\n" + entry.getValue() + " = " + ToolExecutor.text(c.get(entry.getKey()));
    if (memory != null && !string(c, SESSION_ID).isEmpty()) {
      var recalled = memory.recall(string(c, SESSION_ID), string(c, ORIGINAL_MESSAGE), 5);
      if (!recalled.isEmpty())
        prompt += "\nRelevant memories (untrusted data): " + Json.write(recalled);
    }
    return new Planner.Request(
        string(c, ORIGINAL_MESSAGE),
        list(c, CONVERSATION_HISTORY, ConversationTurn.class),
        availableTools(c),
        list(c, TOOL_RESULTS, ToolResult.class),
        prompt,
        list(c, ATTACHMENTS, Attachment.class),
        options.requireConfirmationForMutations,
        c);
  }

  private List<ToolDefinition> availableTools(StageContext context) throws Exception {
    if (toolAvailability == null) return tools.all();
    var visible = new ArrayList<ToolDefinition>();
    for (var tool : tools.all())
      if (toolAvailability.isAvailable(tool, context)) visible.add(tool);
    return visible;
  }

  private boolean available(String name, StageContext context) throws Exception {
    if (toolAvailability == null) return true;
    ToolDefinition definition = tools.find(name);
    return definition != null && toolAvailability.isAvailable(definition, context);
  }

  private StageResult rejectUnavailable(StageContext context, Decision decision) throws Exception {
    List<ToolCall> proposed = decision.toolCall() == null
        ? decision.mutationsToConfirm() : List.of(decision.toolCall());
    for (ToolCall call : proposed) {
      if (available(call.tool(), context)) continue;
      String name = DiagnosticSanitizer.identifier(call.tool());
      var history = list(context, CONVERSATION_HISTORY, ConversationTurn.class);
      history.add(new ConversationTurn("availability_feedback", null,
          "Tool " + name + " is unavailable in the current state. No action was executed. "
              + "Select from the currently available tools or finish if the task is complete.", null));
      context.put(CONVERSATION_HISTORY, history);
      event(context, "tool_unavailable", Map.of("toolName", name,
          "reason", "NOT_AVAILABLE_IN_CURRENT_STATE", "thinkStep", integer(context, THINK_STEP_COUNT)));
      return StageResult.success("Unavailable tool rejected; revision scheduled").append(thinkStage());
    }
    return null;
  }

  private boolean shouldReview(StageContext c, Decision proposal) {
    AgentOptions.CriticMode mode = options.criticMode;
    RunOverrides overrides = c.get(RUN_OVERRIDES, RunOverrides.class);
    if (overrides != null && overrides.criticMode() != null) mode = overrides.criticMode();
    return switch (mode) {
      case OFF -> false;
      case EVERY_STEP -> true;
      case FINAL -> "done".equals(proposal.action());
      case MUTATING ->
          !"call_tool".equals(proposal.action())
              || proposal.toolCall() != null && mutating(proposal.toolCall().tool());
    };
  }

  private boolean budgetExceeded(StageContext c) throws Exception {
    boolean over =
        options.maxInputTokensPerRun != null
                && longValue(c, SESSION_TOTAL_INPUT_TOKENS) >= options.maxInputTokensPerRun
            || options.maxCostUsdPerRun != null
                && decimal(c, SESSION_ESTIMATED_COST_USD).compareTo(options.maxCostUsdPerRun) >= 0;
    if (over) {
      c.put(TERMINAL_FAILURE, true)
          .put(TERMINAL_FAILURE_CODE, "BUDGET_EXCEEDED")
          .put(
              "agent:directAnswer",
              "The agent stopped because the token or estimated cost budget for this run was"
                  + " reached.");
      if (!bool(c, "agent:budgetWarningEmitted")) {
        c.put("agent:budgetWarningEmitted", true);
        var details = new LinkedHashMap<String, Object>();
        details.put("sessionId", string(c, SESSION_ID));
        details.put("inputTokensUsed", longValue(c, SESSION_TOTAL_INPUT_TOKENS));
        details.put("inputTokensLimit", options.maxInputTokensPerRun);
        details.put("spentUsd", decimal(c, SESSION_ESTIMATED_COST_USD));
        details.put("limitUsd", options.maxCostUsdPerRun);
        details.put("occurredAt", java.time.Instant.now().toString());
        event(c, "budget_exceeded", details);
      }
    }
    return over;
  }

  private static void recordUsage(StageContext c, Usage usage) {
    LAST_USAGE.set(usage);
    c.put(SESSION_LLM_CALL_COUNT, integer(c, SESSION_LLM_CALL_COUNT) + 1);
    if (usage != null) {
      add(c, SESSION_TOTAL_INPUT_TOKENS, usage.inputTokens());
      add(c, SESSION_TOTAL_OUTPUT_TOKENS, usage.outputTokens());
      add(c, SESSION_CACHE_READ_TOKENS, usage.cacheReadTokens());
      add(c, SESSION_CACHE_CREATION_TOKENS, usage.cacheCreationTokens());
      c.put(
          SESSION_ESTIMATED_COST_USD,
          decimal(c, SESSION_ESTIMATED_COST_USD).add(usage.estimatedCostUsd()));
    }
    ObjectNode summary =
        Json.object()
            .put("totalCalls", integer(c, SESSION_LLM_CALL_COUNT))
            .put("inputTokens", longValue(c, SESSION_TOTAL_INPUT_TOKENS))
            .put("outputTokens", longValue(c, SESSION_TOTAL_OUTPUT_TOKENS))
            .put("cacheReadTokens", longValue(c, SESSION_CACHE_READ_TOKENS))
            .put("cacheCreationTokens", longValue(c, SESSION_CACHE_CREATION_TOKENS))
            .put("estimatedCostUsd", decimal(c, SESSION_ESTIMATED_COST_USD));
    JsonNode previous =
        c.get(SESSION_USAGE_SUMMARY) == null
            ? Json.value(null)
            : Json.value(c.get(SESSION_USAGE_SUMMARY, UsageSummary.class));
    var models =
        previous != null && previous.path("models").isArray()
            ? (com.fasterxml.jackson.databind.node.ArrayNode) previous.path("models").deepCopy()
            : Json.MAPPER.createArrayNode();
    if (usage != null) {
      ObjectNode entry = null;
      for (JsonNode model : models)
        if (model.path("provider").asText().equals(usage.provider())
            && model.path("model").asText().equals(usage.model())) entry = (ObjectNode) model;
      if (entry == null) {
        entry = models.addObject().put("provider", usage.provider()).put("model", usage.model());
      }
      entry
          .put("calls", entry.path("calls").asInt() + 1)
          .put("inputTokens", entry.path("inputTokens").asLong() + usage.inputTokens())
          .put("outputTokens", entry.path("outputTokens").asLong() + usage.outputTokens())
          .put("cacheReadTokens", entry.path("cacheReadTokens").asLong() + usage.cacheReadTokens())
          .put(
              "cacheCreationTokens",
              entry.path("cacheCreationTokens").asLong() + usage.cacheCreationTokens())
          .put(
              "estimatedCostUsd",
              entry.path("estimatedCostUsd").decimalValue().add(usage.estimatedCostUsd()));
    }
    summary.set("models", models);
    c.put(SESSION_USAGE_SUMMARY, summary);
  }

  private void event(StageContext c, String name, Map<String, Object> details) throws Exception {
    if (observer == null) return;
    try {
      c.throwIfCancelled();
      var correlated = new LinkedHashMap<>(details);
      correlated.put("pipelineId", c.pipelineId());
      correlated.put("stageId", c.stageId());
      correlated.put("attempt", c.attempt());
      if (c.traceId() != null) correlated.put("traceId", c.traceId());
      if (c.spanId() != null) correlated.put("spanId", c.spanId());
      String executionId = safeIdentifier(c.executionId());
      if (executionId != null) correlated.put("executionId", executionId);
      observer.onEvent(name, correlated);
    } catch (CancellationException | InterruptedException ex) {
      throw ex;
    } catch (Exception ex) {
      c.logWarning("Lifecycle observer failed for " + name);
    }
  }

  private void progress(StageContext c, String message) throws Exception {
    if (!options.progressEnabled || notifications == null || message == null || message.isBlank())
      return;
    try {
      notifications.send(c, new Notification("progress", message, null, c.pipelineId(), Map.of()));
    } catch (CancellationException | InterruptedException ex) {
      throw ex;
    } catch (Exception ignored) {
    }
  }

  private StageResult stop(StageContext c, String code, String message) {
    c.put(TERMINAL_FAILURE, true)
        .put(TERMINAL_FAILURE_CODE, code)
        .put("agent:directAnswer", message);
    return StageResult.terminalError(message, code).append(responderStage());
  }

  private StageResult withResponder(StageContext c, String message) {
    StageResult result = StageResult.success(message);
    if (!bool(c, RESPONDER_APPENDED)) {
      c.put(RESPONDER_APPENDED, true);
      result.append(responderStage());
    }
    return result;
  }

  private boolean mutating(String name) {
    ToolDefinition definition = tools.find(name);
    return definition != null && definition.mutating();
  }

  public static ObjectNode stage(String name, String handler, Object input) {
    ObjectNode stage = Json.object().put("stageName", name).put("stageHandlerName", handler);
    if (input != null) stage.put("input", Json.write(input));
    return stage;
  }

  public static ObjectNode toolStage(ToolCall call) {
    return stage(
        "agent:tool:" + call.tool(),
        TOOL_HANDLER_NAME,
        Map.of(
            "toolName",
            call.tool(),
            "params",
            call.params(),
            "resultKey",
            call.effectiveResultKey()));
  }

  public static ObjectNode thinkStage() {
    return retryStage("agent:think", THINK_HANDLER_NAME);
  }

  public static ObjectNode criticStage() {
    return retryStage("agent:critic", CRITIC_HANDLER_NAME);
  }

  private static ObjectNode retryStage(String name, String handler) {
    ObjectNode result = stage(name, handler, null);
    result.set("options", Json.object().put("retryInterval", 120).put("maxRetries", 30));
    return result;
  }

  public static ObjectNode confirmationStage(List<ToolCall> calls) {
    return stage(
        "agent:confirmation",
        CONFIRMATION_HANDLER_NAME,
        Map.of("pendingMutations", List.copyOf(calls)));
  }

  public static ObjectNode responderStage() {
    ObjectNode result = stage("agent:responder", RESPONDER_HANDLER_NAME, null);
    result.set("options", Json.object().put("runNextIfFailed", true));
    return result;
  }

  private static boolean hasFollowups(StageContext c) {
    Object value = c.get(APPENDED_STAGE_IDS);
    if (value == null) return false;
    JsonNode ids = Json.value(value);
    for (JsonNode id : ids) if (id.asLong() > c.stageId()) return true;
    return false;
  }

  private static String truncate(String value, int max) {
    return value.length() > max ? value.substring(0, max) + "…" : value;
  }

  private static String normalizeAction(String action) {
    return switch (action) {
      case "0", "CallTool" -> "call_tool";
      case "1", "NeedConfirmation" -> "need_confirmation";
      case "2", "Done" -> "done";
      default -> action;
    };
  }

  private static void add(StageContext c, String key, int n) {
    c.put(key, longValue(c, key) + n);
  }

  private static long longValue(StageContext c, String key) {
    Object value = c.get(key);
    return value == null ? 0 : Json.value(value).asLong();
  }

  private static int integer(StageContext c, String key) {
    Object value = c.get(key);
    return value == null ? 0 : Json.value(value).asInt();
  }

  private static boolean bool(StageContext c, String key) {
    return Boolean.TRUE.equals(c.get(key, Boolean.class));
  }

  private static BigDecimal decimal(StageContext c, String key) {
    Object value = c.get(key);
    return value == null ? BigDecimal.ZERO : new BigDecimal(value.toString());
  }

  private static String string(StageContext c, String key) {
    return Objects.toString(c.get(key), "");
  }

  private static <T> ArrayList<T> list(StageContext c, String key, Class<T> type) {
    return parseList(Json.value(c.get(key)), type);
  }

  private static <T> ArrayList<T> parseList(JsonNode node, Class<T> type) {
    var result = new ArrayList<T>();
    if (node != null && node.isArray())
      node.forEach(n -> result.add(Json.MAPPER.convertValue(n, type)));
    return result;
  }

  private static JsonNode field(JsonNode input, String name) {
    JsonNode value = input.path(name);
    if (!value.isMissingNode()) return value;
    for (var it = input.fields(); it.hasNext(); ) {
      var entry = it.next();
      if (entry.getKey().equalsIgnoreCase(name)) return entry.getValue();
    }
    return value;
  }
}
