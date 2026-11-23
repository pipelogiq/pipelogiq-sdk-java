package io.pipelogiq.sdk.core.execution;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.JsonNode;
import io.pipelogiq.sdk.core.Json;
import io.pipelogiq.sdk.core.api.ApiException;
import java.sql.SQLException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import org.junit.jupiter.api.Test;

class StageDiagnosticsTest {
  private static final String PRIVATE = "secret-api-key customer@example.invalid raw-model-text";
  private static final String PARENT = "00-0123456789abcdef0123456789abcdef-0123456789abcdef-01";

  @Test
  void failedStageRetainsSafeCauseFramesSqlCodeAndCorrelationInWireAndHostLogs() {
    List<String> hostLogs = new ArrayList<>();
    Logger logger = Logger.getLogger("io.pipelogiq.sdk.diagnostics");
    Handler capture = new Handler() {
      public void publish(LogRecord record) { hostLogs.add(record.getMessage()); }
      public void flush() {}
      public void close() {}
    };
    logger.addHandler(capture);
    try {
      var registry = new HandlerRegistry().register("work", Void.class, () -> (input, context) -> {
        context.put("unfinished", PRIVATE);
        var cause = new SQLException(PRIVATE, "08006", 77777);
        cause.setStackTrace(new StackTraceElement[] {
          new StackTraceElement("example.Database", "lookup", PRIVATE, 123)
        });
        throw new IllegalArgumentException(PRIVATE, cause);
      });
      var result = registry.execute(dispatch());
      assertEquals("UNHANDLED_EXCEPTION", result.path("errorCode").asText());
      assertFalse(result.path("retryable").asBoolean());
      assertTrue(result.path("contextItems").isEmpty());
      var failed = diagnostic(result, "stage.failed");
      assertEquals("java.lang.IllegalArgumentException", failed.path("errorType").asText());
      assertEquals(List.of("java.lang.IllegalArgumentException", "java.sql.SQLException"),
          Json.MAPPER.convertValue(failed.path("causeTypes"), List.class));
      assertEquals("08006", failed.path("sqlState").asText());
      assertEquals(77777, failed.path("sqlVendorCode").asInt());
      assertTrue(failed.path("stackFrames").toString().contains("example.Database"));
      assertTrue(failed.path("stackFrames").toString().contains("123"));
      assertEquals(7, failed.path("pipelineId").asLong());
      assertEquals(8, failed.path("stageId").asLong());
      assertEquals("execution-9", failed.path("executionId").asText());
      assertEquals(2, failed.path("attempt").asInt());
      assertEquals("work", failed.path("handler").asText());
      assertEquals(result.path("traceId"), failed.path("traceId"));
      assertEquals(result.path("spanId"), failed.path("spanId"));
      assertEquals(diagnostic(result, "stage.started").path("traceId"), failed.path("traceId"));
      assertEquals("0123456789abcdef0123456789abcdef", failed.path("traceId").asText());
      assertTrue(failed.path("durationMs").asLong() >= 0);
      assertFalse(result.toString().contains(PRIVATE));
      assertFalse(String.join("\n", hostLogs).contains(PRIVATE));
      assertTrue(hostLogs.stream().map(Json::parse).anyMatch(failed::equals));
    } finally {
      logger.removeHandler(capture);
    }
  }

  @Test
  void successfulCompletionAndReturnedFailureAreBothLoggedWithoutPayload() {
    for (boolean success : List.of(true, false)) {
      var registry = new HandlerRegistry().register("work", Void.class,
          () -> (input, context) -> success ? StageResult.success(PRIVATE)
              : StageResult.terminalError(PRIVATE, "BUSINESS_REJECTED"));
      var result = registry.execute(dispatch());
      var completed = diagnostic(result, success ? "stage.completed" : "stage.failed");
      assertFalse(result.path("logs").toString().contains(PRIVATE));
      if (!success) assertEquals("BUSINESS_REJECTED", completed.path("errorCode").asText());
    }
  }

  @Test
  void nestedHttpBodyIsExcludedAndCauseCyclesAreBounded() {
    var registry = new HandlerRegistry().register("work", Void.class, () -> (input, context) -> {
      var cause = new ApiException(503, PRIVATE, Duration.ofSeconds(1));
      var outer = new IllegalStateException(PRIVATE, cause);
      cause.initCause(outer);
      throw outer;
    });
    var result = registry.execute(dispatch());
    var failed = diagnostic(result, "stage.failed");
    assertEquals(503, failed.path("httpStatus").asInt());
    assertTrue(failed.path("causeChainTruncated").asBoolean());
    assertEquals(2, failed.path("causeTypes").size());
    assertTrue(failed.path("stackFrames").size() <= 16);
    assertFalse(result.toString().contains(PRIVATE));
  }

  @Test
  void messagesPreserveFailureExplanationAndMaskCredentialsAcrossCauses() {
    var registry = new HandlerRegistry().register("work", Void.class, () -> (input, context) -> {
      throw new IllegalStateException("Failed to load case; password=secret-value",
          new SQLException("Connection refused; api_key=sk-proj-aaaaaaaaaaaa contact=client@example.invalid",
              "08006", 7));
    });
    var failed = diagnostic(registry.execute(dispatch()), "stage.failed");
    assertEquals("Failed to load case; password=[REDACTED]", failed.path("errorMessage").asText());
    assertEquals("Connection refused; api_key=[REDACTED] contact=[REDACTED_EMAIL]",
        failed.path("causeMessages").path(1).asText());
    assertEquals(2, failed.path("causeMessages").size());
    for (String secret : List.of("secret-value", "sk-proj-aaaaaaaaaaaa", "client@example.invalid"))
      assertFalse(failed.toString().contains(secret));
  }

  private static com.fasterxml.jackson.databind.node.ObjectNode dispatch() {
    return Json.object().put("pipelineId", 7).put("stageId", 8)
        .put("executionId", "execution-9").put("attempt", 2)
        .put("stageHandlerName", "work").put("traceparent", PARENT);
  }

  private static JsonNode diagnostic(JsonNode result, String event) {
    for (var log : result.path("logs")) {
      var entry = Json.parse(log.path("message").asText());
      if (event.equals(entry.path("event").asText())) return entry;
    }
    throw new AssertionError("Missing event: " + event);
  }
}
