package io.pipelogiq.sdk.agent.llm;

import io.pipelogiq.sdk.core.diagnostics.DiagnosticDetails;
import io.pipelogiq.sdk.core.diagnostics.DiagnosticSanitizer;
import java.util.*;
import io.pipelogiq.sdk.agent.model.Usage;

/** Structured parser diagnostic; the raw model response is deliberately not retained. */
public final class LlmFormatException extends IllegalArgumentException implements DiagnosticDetails {
  private final Map<String, Object> details;
  private final Usage tokenUsage;

  LlmFormatException(IllegalArgumentException cause, Map<String, Object> details, Usage tokenUsage) {
    super(DiagnosticSanitizer.message(cause.getMessage()), cause);
    this.details = Collections.unmodifiableMap(new LinkedHashMap<>(details));
    this.tokenUsage = tokenUsage;
  }

  /** Provider usage for the rejected completion, when supplied. */
  public Usage tokenUsage() { return tokenUsage; }

  @Override
  public Map<String, Object> diagnosticDetails() { return details; }
}
