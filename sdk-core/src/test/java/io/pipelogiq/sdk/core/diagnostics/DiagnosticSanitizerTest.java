package io.pipelogiq.sdk.core.diagnostics;

import static org.junit.jupiter.api.Assertions.*;
import java.util.List;
import java.util.Map;
import io.pipelogiq.sdk.core.Json;
import org.junit.jupiter.api.Test;

class DiagnosticSanitizerTest {
  @Test
  void masksConfiguredCredentialsAndCommonFormsWhileKeepingExplanation() {
    String result = DiagnosticSanitizer.message(
        "Connection refused: arbitrary-configured-key Authorization: Bearer secret-token "
            + "password=\"value with spaces\" api_key='other value' client@example.invalid "
            + "https://user:pass@host/path?token=query-secret\nnext", List.of("arbitrary-configured-key"));
    assertTrue(result.startsWith("Connection refused:"));
    for (String secret : List.of("arbitrary-configured-key", "secret-token", "value with spaces",
        "other value", "client@example.invalid", "user:pass", "query-secret"))
      assertFalse(result.contains(secret), secret);
    assertFalse(result.contains("\n"));
  }

  @Test
  void limitsMessagesAndOmitsPayloadAssignments() {
    assertTrue(DiagnosticSanitizer.message("x".repeat(20000)).length() < 1100);
    assertEquals("Bad request params=[REDACTED_PAYLOAD]",
        DiagnosticSanitizer.message("Bad request params={\"private\":\"contents\"} extra"));
    assertEquals("unexpected_step", DiagnosticSanitizer.identifier("unexpected_step"));
    assertEquals("[REDACTED_INVALID_IDENTIFIER]", DiagnosticSanitizer.identifier("user@example.invalid"));
  }
  @Test
  void explicitMetadataCannotAccidentallyIncludeNestedPayloads() {
    class DetailedFailure extends RuntimeException implements DiagnosticDetails {
      DetailedFailure() { super("Unable to parse action"); }
      public Map<String, Object> diagnosticDetails() {
        return Map.of("modelResponsePreview", Map.of("action", "unexpected_step", "paramsType", "object"),
            "nested", Map.of("rawResponse", "PRIVATE_RESPONSE", "params", Map.of("key", "PRIVATE_PARAMS"),
                "reasoning", "PRIVATE_REASONING", "api_key", "PRIVATE_KEY"));
      }
    }
    var event = Json.object();
    DiagnosticSanitizer.exception(event, new DetailedFailure());
    assertTrue(event.toString().contains("unexpected_step"));
    assertTrue(event.toString().contains("paramsType"));
    assertFalse(event.toString().contains("PRIVATE_"));
  }

}
