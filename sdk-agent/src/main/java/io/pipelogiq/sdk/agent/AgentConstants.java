package io.pipelogiq.sdk.agent;

/** Context keys and handler names shared with the .NET SDK and server. */
public final class AgentConstants {
  private AgentConstants() {}

  public static final String SESSION_ID = "agent:sessionId";
  public static final String REPLY_TARGET = "agent:replyTarget";
  public static final String USER_ID = "agent:userId";
  public static final String ORIGINAL_MESSAGE = "agent:originalMessage";
  public static final String TOOL_RESULTS = "agent:toolResults";
  public static final String RESPONDER_STAGE_ID = "agent:responderStageId";
  public static final String RESPONDER_APPENDED = "agent:responderAppended";
  public static final String APPENDED_STAGE_IDS = "pipelogiq:appendedStageIds";
  public static final String APPROVAL_DECISION = "agent:approved";
  public static final String APPROVAL_DECISION_CONSUMED = "agent:approvalDecisionConsumed";
  public static final String REJECTION_REASON = "agent:rejectionReason";
  public static final String PENDING_APPROVAL_MUTATIONS = "agent:pendingApprovalMutations";
  public static final String APPROVED_MUTATIONS = "agent:approvedMutations";
  public static final String FINAL_RESPONSE = "agent:finalResponse";
  public static final String PENDING_NOTIFICATION = "agent:pendingNotification";
  public static final String ATTACHMENTS = "agent:attachments";
  public static final String RUN_OVERRIDES = "agent:runOverrides";
  public static final String CONVERSATION_HISTORY = "agent:conversationHistory";
  public static final String RESPONSE_FORMAT_RETRY_COUNT = "agent:responseFormatRetryCount";
  public static final String RESPONSE_FORMAT_ERROR = "agent:responseFormatError";
  public static final String THINK_STEP_COUNT = "agent:thinkStepCount";
  public static final String CRITIC_MODE = "agent:criticMode";
  public static final String PENDING_PROPOSAL = "agent:pendingProposal";
  public static final String CRITIC_REJECTION_COUNT = "agent:criticRejectionCount";
  public static final String LAST_CRITIC_FEEDBACK = "agent:lastCriticFeedback";
  public static final String TOOL_FAILURE_COUNT_PREFIX = "agent:toolFailures:";
  public static final String SESSION_TOTAL_INPUT_TOKENS = "agent:session:inputTokens";
  public static final String SESSION_TOTAL_OUTPUT_TOKENS = "agent:session:outputTokens";
  public static final String SESSION_CACHE_READ_TOKENS = "agent:session:cacheReadTokens";
  public static final String SESSION_CACHE_CREATION_TOKENS = "agent:session:cacheCreationTokens";
  public static final String SESSION_ESTIMATED_COST_USD = "agent:session:estimatedCostUsd";
  public static final String SESSION_LLM_CALL_COUNT = "agent:session:llmCallCount";
  public static final String SESSION_USAGE_SUMMARY = "agent:session:usageSummary";
  public static final String TERMINAL_FAILURE = "agent:terminalFailure";
  public static final String TERMINAL_FAILURE_CODE = "agent:terminalFailureCode";
  public static final String ORCHESTRATOR_HANDLER_NAME = "AgentOrchestratorHandler";
  public static final String TOOL_HANDLER_NAME = "AgentToolHandler";
  public static final String CONFIRMATION_HANDLER_NAME = "AgentConfirmationHandler";
  public static final String RESPONDER_HANDLER_NAME = "AgentResponderHandler";
  public static final String THINK_HANDLER_NAME = "AgentThinkHandler";
  public static final String CRITIC_HANDLER_NAME = "AgentCriticHandler";
}
