package io.pipelogiq.sdk.agent.model;

public record ToolResult(
    String toolName,
    String resultKey,
    String responseBody,
    int statusCode,
    boolean isSuccess,
    boolean isMutating) {}
