package io.pipelogiq.sdk.agent.llm;

import io.pipelogiq.sdk.core.Json;
import io.pipelogiq.sdk.core.diagnostics.DiagnosticDetails;
import io.pipelogiq.sdk.core.diagnostics.DiagnosticSanitizer;
import java.util.*;

/** HTTP provider failure. Raw response body is available explicitly, never logged by default. */
public final class LlmException extends RuntimeException implements DiagnosticDetails {
  private final int statusCode;
  private final String body;
  private final Map<String, Object> details;

  public LlmException(Provider provider, int statusCode, String body) {
    this(provider, statusCode, body, null, null, null, List.of());
  }

  LlmException(Provider provider, int statusCode, String body, String model, Step step,
      String requestId, Collection<String> secrets) {
    this(statusCode, body, details(provider, statusCode, body, model, step, requestId, secrets));
  }

  private LlmException(int statusCode, String body, Map<String, Object> details) {
    super(details.get("provider") + " request failed with HTTP " + statusCode
        + (details.containsKey("providerErrorCode") ? " (" + details.get("providerErrorCode") + ")" : "")
        + (details.containsKey("providerErrorMessage") ? ": " + details.get("providerErrorMessage") : ""));
    this.statusCode = statusCode;
    this.body = body;
    this.details = Collections.unmodifiableMap(details);
  }

  private static Map<String, Object> details(Provider provider, int status, String body,
      String model, Step step, String requestId, Collection<String> secrets) {
    var details = new LinkedHashMap<String, Object>();
    details.put("provider", provider.name());
    details.put("httpStatus", status);
    if (model != null) details.put("model", DiagnosticSanitizer.identifier(model));
    if (step != null) details.put("step", step.name());
    if (requestId != null) details.put("providerRequestId", DiagnosticSanitizer.identifier(requestId));
    try {
      var root = Json.parse(body);
      var error = root.path("error");
      for (String key : List.of("code", "type", "message")) {
        var value = error.path(key);
        if (!value.isValueNode() || value.isNull()) continue;
        String clean = DiagnosticSanitizer.message(value.asText(), secrets);
        details.put("providerError" + Character.toUpperCase(key.charAt(0)) + key.substring(1), clean);
      }
      if (!details.containsKey("providerRequestId") && root.path("request_id").isTextual())
        details.put("providerRequestId", DiagnosticSanitizer.identifier(root.path("request_id").asText()));
    } catch (RuntimeException ignored) {
      // Arbitrary error pages and raw response bodies must not enter operational diagnostics.
    }
    return details;
  }

  @Override
  public Map<String, Object> diagnosticDetails() { return details; }

  public int statusCode() { return statusCode; }

  public String body() { return body; }

  public boolean rateLimited() { return statusCode == 429; }

  public boolean invalidRequest() {
    return statusCode == 400 || statusCode == 401 || statusCode == 403
        || statusCode == 404 || statusCode == 422;
  }
}
