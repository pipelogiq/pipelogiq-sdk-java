package io.pipelogiq.sdk.agent.model;

public record ConversationTurn(String type, String toolName, String content, Boolean approved) {}
