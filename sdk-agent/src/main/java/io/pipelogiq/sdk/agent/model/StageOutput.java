package io.pipelogiq.sdk.agent.model;

import com.fasterxml.jackson.databind.JsonNode;

/** Structured output displayed by the Pipelogiq UI, matching .NET. */
public record StageOutput(String raw, String llmOperation, Usage llmUsage, JsonNode sessionUsage) {}
