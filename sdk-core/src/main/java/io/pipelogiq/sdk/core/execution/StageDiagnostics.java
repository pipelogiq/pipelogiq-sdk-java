package io.pipelogiq.sdk.core.execution;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.databind.JsonNode;
import io.pipelogiq.sdk.core.Json;
import io.pipelogiq.sdk.core.diagnostics.DiagnosticSanitizer;
import io.pipelogiq.sdk.core.api.ApiException;
import java.sql.SQLException;
import java.time.Instant;
import java.util.Collections;
import java.util.IdentityHashMap;

/** Internal, bounded diagnostics: retain sanitized explanations, never serialize stage payloads. */
final class StageDiagnostics {
  private static final System.Logger LOGGER = System.getLogger("io.pipelogiq.sdk.diagnostics");

  private StageDiagnostics() {}

  static void started(StageContext context) {
    emit(context, event(context, "stage.started"), false);
  }

  static void finished(StageContext context, ObjectNode result, Throwable error, long started) {
    boolean failed = !result.path("isSuccess").asBoolean();
    ObjectNode event = event(context, failed ? "stage.failed" : "stage.completed");
    event.put("durationMs", Math.max(0, (System.nanoTime() - started) / 1_000_000));
    if (failed) event.put("errorCode", identifier(result.path("errorCode").asText("STAGE_FAILED")));
    if (error != null) exception(event, error);
    emit(context, event, failed);
    // StageResult already took a snapshot before the completion diagnostic was added.
    result.set("logs", Json.value(context.logs()));
  }

  static void cancelled(StageContext context, Throwable error, long started) {
    ObjectNode event = event(context, "stage.cancelled")
        .put("durationMs", Math.max(0, (System.nanoTime() - started) / 1_000_000))
        .put("errorCode", "CANCELLED");
    exception(event, error);
    emit(context, event, false);
  }

  /** Transport diagnostics are local: mutating an already-built result would break retry identity. */
  static void transport(
      StageContext context, JsonNode dispatch, String name, String code, Throwable error) {
    try {
      transportLog(context, dispatch, name, code, error);
    } catch (RuntimeException ignored) {
      // Diagnostics, including a custom Throwable or logging adapter, never affect delivery.
    }
  }

  private static void transportLog(
      StageContext context, JsonNode dispatch, String name, String code, Throwable error) {
    ObjectNode entry;
    if (context != null) entry = event(context, name);
    else {
      entry = Json.object().put("timestamp", Instant.now().toString()).put("event", name);
      if (dispatch != null && dispatch.isObject()) {
        for (String key : new String[] {"pipelineId", "stageId", "attempt"})
          if (dispatch.hasNonNull(key)) entry.put(key, dispatch.path(key).asLong());
        for (String key : new String[] {"executionId", "traceId", "spanId"})
          if (dispatch.hasNonNull(key)) entry.put(key, identifier(dispatch.path(key).asText()));
        entry.put("handler", identifier(dispatch.path("stageHandlerName").asText()));
        String parent = dispatch.path("traceparent").asText("");
        if (!entry.hasNonNull("traceId")
            && parent.matches("00-[0-9a-f]{32}-[0-9a-f]{16}-[0-9a-f]{2}"))
          entry.put("traceId", parent.substring(3, 35));
      }
    }
    entry.put("errorCode", code);
    if (error != null) exception(entry, error);
    try {
      LOGGER.log(System.Logger.Level.WARNING, Json.write(entry));
    } catch (RuntimeException ignored) {
      // A logging adapter must not influence leases, reporting, or acknowledgement.
    }
  }

  private static ObjectNode event(StageContext context, String name) {
    return Json.object()
        .put("timestamp", Instant.now().toString())
        .put("event", name)
        .put("traceId", identifier(context.traceId()))
        .put("spanId", identifier(context.spanId()))
        .put("pipelineId", context.pipelineId())
        .put("stageId", context.stageId())
        .put("executionId", identifier(context.executionId()))
        .put("attempt", context.attempt())
        .put("handler", identifier(context.metadata().path("stageHandlerName").asText()));
  }

  private static String identifier(String value) {
    return value != null && value.matches("[A-Za-z0-9_.$:+-]{1,160}") ? value : null;
  }

  private static void exception(ObjectNode event, Throwable error) {
    event.put("errorType", error.getClass().getName());
    DiagnosticSanitizer.exception(event, error);
    var causes = event.putArray("causeTypes");
    var frames = event.putArray("stackFrames");
    var seen = Collections.newSetFromMap(new IdentityHashMap<Throwable, Boolean>());
    Throwable cause = error;
    for (int depth = 0; cause != null && depth < 6 && seen.add(cause); depth++) {
      causes.add(cause.getClass().getName());
      StackTraceElement[] stack = cause.getStackTrace();
      for (int index = 0; index < Math.min(8, stack.length); index++) {
        StackTraceElement frame = stack[index];
        // File names and Throwable.toString() are deliberately excluded.
        frames.addObject().put("cause", depth).put("class", frame.getClassName())
            .put("method", frame.getMethodName()).put("line", frame.getLineNumber());
      }
      if (cause instanceof SQLException sql && !event.has("sqlState")) {
        String state = sql.getSQLState();
        if (state != null && state.matches("[A-Za-z0-9]{5}")) event.put("sqlState", state);
        event.put("sqlVendorCode", sql.getErrorCode());
      }
      if (cause instanceof ApiException api) event.put("httpStatus", api.statusCode());
      cause = cause.getCause();
    }
    if (cause != null) event.put("causeChainTruncated", true);
  }

  private static void emit(StageContext context, ObjectNode event, boolean failed) {
    String json = Json.write(event);
    if (failed) context.logError(json);
    else context.logInfo(json);
    try {
      LOGGER.log(failed ? System.Logger.Level.ERROR : System.Logger.Level.INFO, json);
    } catch (RuntimeException ignored) {
      // A host logging adapter must not change stage execution outcomes.
    }
  }
}
