package io.pipelogiq.sdk.core.execution;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.node.ObjectNode;
import io.pipelogiq.sdk.core.Json;
import io.pipelogiq.sdk.core.TraceContext;
import java.io.IOException;
import java.math.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import org.junit.jupiter.api.Test;

class HandlerRegistryTest {
  record Input(String name, int count) {}

  private ObjectNode dispatch(String input) {
    return Json.object()
        .put("pipelineId", 7)
        .put("stageId", 8)
        .put("executionId", "exec")
        .put("attempt", 2)
        .put("stageHandlerName", "work")
        .put("input", input);
  }

  @Test
  void typedInputAndMetadataArePreserved() {
    HandlerRegistry registry =
        new HandlerRegistry()
            .register(
                "work",
                Input.class,
                () ->
                    (input, ctx) -> {
                      assertEquals("boat", input.name());
                      assertEquals(2, input.count());
                      assertEquals(7, ctx.pipelineId());
                      assertEquals("exec", ctx.executionId());
                      assertEquals(2, ctx.attempt());
                      return StageResult.success("done").context("answer", 42);
                    });
    var result = registry.execute(dispatch("{\"name\":\"boat\",\"count\":2}"));
    assertTrue(result.path("isSuccess").asBoolean());
    assertTrue(result.path("retryable").isNull());
    assertEquals("42", find(result, "answer").path("value").asText());
    assertEquals("System.Int32", find(result, "answer").path("valueType").asText());
  }

  @Test
  void badInputIsTerminalAndDoesNotConstructHandler() {
    AtomicInteger created = new AtomicInteger();
    var registry =
        new HandlerRegistry()
            .register(
                "work",
                Input.class,
                () -> {
                  created.incrementAndGet();
                  return (input, ctx) -> StageResult.success("bad");
                });
    var result = registry.execute(dispatch("not-json"));
    assertEquals(0, created.get());
    assertEquals("VALIDATION_ERROR", result.path("errorCode").asText());
    assertFalse(result.path("retryable").asBoolean());
  }

  @Test
  void historicalPascalCaseDotnetEnvelopeAndContextRemainReadable() {
    var wire =
        Json.object()
            .put("StageId", 8)
            .put("PipelineId", 7)
            .put("StageHandlerName", "work")
            .put("Input", "{\"NAME\":\"boat\",\"COUNT\":2}");
    wire.putArray("ContextItems")
        .add(
            Json.object()
                .put("Key", "Secret")
                .put("Value", "\"value\"")
                .put("ValueType", "System.String")
                .put("IsSensitive", true));
    var registry =
        new HandlerRegistry()
            .register(
                "work",
                Input.class,
                () ->
                    (input, context) -> {
                      assertEquals("boat", input.name());
                      assertEquals(7, context.pipelineId());
                      assertEquals("value", context.get("secret"));
                      return StageResult.success("done").context("secret", "new");
                    });
    var result = registry.execute(wire);
    assertTrue(result.path("isSuccess").asBoolean());
    assertTrue(find(result, "Secret").path("isSensitive").asBoolean());
    assertEquals(8, result.path("stageId").asInt());
  }

  @Test
  void noInputHandlerUsesVoidAndMissingHandlerIsTerminal() {
    var registry =
        new HandlerRegistry()
            .register("work", Void.class, () -> (input, ctx) -> StageResult.success("done"));
    assertTrue(registry.execute(dispatch(null)).path("isSuccess").asBoolean());
    assertEquals(
        "INVALID_STATE",
        registry
            .execute(dispatch(null).put("stageHandlerName", "absent"))
            .path("errorCode")
            .asText());
  }

  @Test
  void factoriesHaveFreshOwnedScopeAndInstancesRemainCallerOwned() {
    AtomicInteger created = new AtomicInteger(), closed = new AtomicInteger();
    class Handler implements StageHandler<Void>, AutoCloseable {
      Handler() {
        created.incrementAndGet();
      }

      public StageResult execute(Void input, StageContext ctx) {
        return StageResult.success("done");
      }

      public void close() {
        closed.incrementAndGet();
      }
    }
    var registry = new HandlerRegistry().register("work", Void.class, Handler::new);
    registry.execute(dispatch(null));
    registry.execute(dispatch(null));
    assertEquals(2, created.get());
    assertEquals(2, closed.get());
    registry = new HandlerRegistry().registerInstance("work", Void.class, new Handler());
    registry.execute(dispatch(null));
    assertEquals(3, created.get());
    assertEquals(2, closed.get());
  }

  @Test
  void exceptionsAreClassifiedWithSanitizedMessagesAndWithoutPartialContext() {
    var registry =
        new HandlerRegistry()
            .register(
                "work",
                Void.class,
                () ->
                    (input, ctx) -> {
                      ctx.put("unfinished", "secret");
                      throw new IOException("token=secret");
                    });
    var result = registry.execute(dispatch(null));
    assertEquals("TRANSPORT_UNAVAILABLE", result.path("errorCode").asText());
    assertTrue(result.path("retryable").asBoolean());
    assertFalse(result.toString().contains("secret"));
    assertTrue(result.path("contextItems").isEmpty());
    registry = new HandlerRegistry().register(
        "work",
        Void.class,
        () ->
            (input, ctx) -> {
              throw new IllegalArgumentException("Invalid setting: password=secret");
            });
    result = registry.execute(dispatch(null));
    assertEquals("UNHANDLED_EXCEPTION", result.path("errorCode").asText());
    assertFalse(result.path("retryable").asBoolean());
    assertFalse(result.toString().contains("secret"));
    assertTrue(result.path("logs").toString().contains("Invalid setting: password=[REDACTED]"));
  }

  @Test
  void contextPatchDetectsNestedMutationsAndUsesCanonicalKeys() {
    ObjectNode wire = dispatch(null);
    wire.putArray("contextItems")
        .add(StageContext.encode("nested", new LinkedHashMap<>(Map.of("value", 1)), false))
        .add(StageContext.encode("DeleteMe", 123, true))
        .add(StageContext.encode("secret", "old", true))
        .add(StageContext.encode("unchanged", true, false));
    StageContext context = new StageContext(wire);
    context.get("NESTED", Map.class).put("value", 2);
    context.remove("deleteme");
    context.put("SECRET", "new");
    var patch = StageResult.success("done").toJson(context);
    assertEquals(3, patch.path("contextItems").size());
    assertTrue(find(patch, "DeleteMe").path("isDeleted").asBoolean());
    assertTrue(find(patch, "secret").path("isSensitive").asBoolean());
    assertEquals("{\"value\":2}", find(patch, "nested").path("value").asText());
  }

  @Test
  void originalSensitiveFlagSurvivesDeleteThenReplacement() {
    var wire = dispatch(null);
    wire.putArray("contextItems").add(StageContext.encode("Secret", "a", true));
    var context = new StageContext(wire);
    context.remove("secret");
    context.put("secret", "b");
    assertTrue(context.delta().get(0).path("isSensitive").asBoolean());
    assertEquals("Secret", context.delta().get(0).path("key").asText());
  }

  @Test
  void legacyUnserializedValuesAndClrQualifiedTypesAreReadable() {
    var wire = dispatch(null);
    wire.putArray("contextItems")
        .add(
            Json.object()
                .put("key", "legacy")
                .put("value", "plain text")
                .put("valueType", "Unknown.Type, v1"))
        .add(
            Json.object()
                .put("key", "typed")
                .put("value", "123")
                .put("valueType", "System.Int32, System.Private.CoreLib"));
    var context = new StageContext(wire);
    assertEquals("plain text", context.get("legacy"));
    assertEquals(123, context.get("typed", Integer.class));
    assertTrue(context.delta().isEmpty());
  }

  @Test
  void decimalIntegerAndTimestampContextPreserveCrossLanguageTypes() {
    BigDecimal decimal = new BigDecimal("12345678901234567890.12345678");
    BigInteger integer = new BigInteger("1234567890123456789012345678901234567890");
    OffsetDateTime date = OffsetDateTime.parse("2026-09-16T14:00:00+03:00");
    var wire = dispatch(null);
    wire.putArray("contextItems")
        .add(StageContext.encode("decimal", decimal, false))
        .add(StageContext.encode("integer", integer, false))
        .add(StageContext.encode("date", date, false));
    assertEquals(
        "System.Decimal", StageContext.encode("x", decimal, false).path("valueType").asText());
    assertEquals(
        "System.Numerics.BigInteger",
        StageContext.encode("x", integer, false).path("valueType").asText());
    assertEquals(
        "System.DateTimeOffset",
        StageContext.encode("x", Instant.now(), false).path("valueType").asText());
    var context = new StageContext(wire);
    assertEquals(decimal, context.get("decimal"));
    assertEquals(integer, context.get("integer"));
    assertEquals(date, context.get("date", OffsetDateTime.class));
    assertTrue(context.delta().isEmpty());
  }

  @Test
  void explicitResultContextOverridesMutationsWithoutLosingSensitivity() {
    var wire = dispatch(null);
    wire.putArray("contextItems").add(StageContext.encode("secret", "a", true));
    var context = new StageContext(wire);
    context.put("secret", "b");
    var result =
        StageResult.success("done")
            .context("secret", "c")
            .sensitiveContext("newSecret", "d")
            .append(Json.object().put("stageName", "next"))
            .toJson(context);
    assertEquals("\"c\"", find(result, "secret").path("value").asText());
    assertTrue(find(result, "secret").path("isSensitive").asBoolean());
    assertTrue(find(result, "newSecret").path("isSensitive").asBoolean());
    assertEquals(1, result.path("appendedStages").size());
  }

  @Test
  void cancellationIsCooperativeAndDoesNotBecomeBusinessFailure() {
    var context = new StageContext(dispatch(null));
    context.cancel();
    var registry =
        new HandlerRegistry()
            .register("work", Void.class, () -> (input, ctx) -> StageResult.success("bad"));
    assertThrows(CancellationException.class, () -> registry.execute(dispatch(null), context));
  }

  @Test
  void runningRegistryRejectsMutationAndCanBeReusedAfterStop() {
    var registry = new HandlerRegistry();
    assertThrows(IllegalStateException.class, registry::freeze);
    registry.register("work", Void.class, () -> (input, ctx) -> StageResult.success("done"));
    registry.freeze();
    assertThrows(
        IllegalStateException.class,
        () ->
            registry.register("new", Void.class, () -> (input, ctx) -> StageResult.success("bad")));
    registry.unfreeze();
    registry.register("new", Void.class, () -> (input, ctx) -> StageResult.success("done"));
    assertEquals(2, registry.names().size());
  }

  @Test
  void traceChildIsBoundForNestedOperationsAndRestoresAmbientContext() {
    String parent = "00-0123456789abcdef0123456789abcdef-0123456789abcdef-00";
    var wire = dispatch(null).put("traceparent", parent).put("tracestate", "vendor=state");
    var previous = TraceContext.create();
    try (var scope = previous.makeCurrent()) {
      var registry =
          new HandlerRegistry()
              .register(
                  "work",
                  Void.class,
                  () ->
                      (input, ctx) -> {
                        assertEquals(ctx.traceparent(), TraceContext.current().traceparent());
                        assertEquals("vendor=state", TraceContext.current().tracestate());
                        return StageResult.success("done");
                      });
      var result = registry.execute(wire);
      assertEquals(previous, TraceContext.current());
      String child = result.path("traceparent").asText();
      assertTrue(child.startsWith("00-0123456789abcdef0123456789abcdef-"));
      assertTrue(child.endsWith("-00"));
      assertNotEquals(parent, child);
    }
    assertNull(TraceContext.current());
  }

  @Test
  void resultClassificationsAndRoutingPreserveExplicitValues() {
    var context = new StageContext(dispatch(null));
    var result =
        StageResult.waitingForApproval("approve")
            .nextStageId(14)
            .runNextIfCurrentFailed(true)
            .toJson(context);
    assertTrue(result.path("isWaitingForApproval").asBoolean());
    assertEquals(14, result.path("nextStageId").asInt());
    assertTrue(result.path("runNextIfCurrentFailed").asBoolean());
    assertEquals(
        "RATE_LIMIT_EXCEEDED",
        StageResult.rateLimitExceeded("wait").toJson(context).path("errorCode").asText());
    assertFalse(StageResult.businessRejected("no").toJson(context).path("retryable").asBoolean());
  }

  private com.fasterxml.jackson.databind.JsonNode find(ObjectNode result, String key) {
    for (var item : result.path("contextItems"))
      if (item.path("key").asText().equals(key)) return item;
    throw new AssertionError("Missing context key " + key);
  }
}
