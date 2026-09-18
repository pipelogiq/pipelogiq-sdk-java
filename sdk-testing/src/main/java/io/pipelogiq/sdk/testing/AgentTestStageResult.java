package io.pipelogiq.sdk.testing;

/** The actual production handler outcome observed at a JSON boundary. */
public record AgentTestStageResult(
    String handlerName, boolean isSuccess, boolean isWaitingForApproval, String errorCode) {}
