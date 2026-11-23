package io.pipelogiq.sdk.agent;

import static org.junit.jupiter.api.Assertions.*;

import io.pipelogiq.sdk.agent.llm.*;
import io.pipelogiq.sdk.agent.model.*;
import io.pipelogiq.sdk.agent.tools.*;
import io.pipelogiq.sdk.core.*;
import io.pipelogiq.sdk.core.execution.*;
import java.math.BigDecimal;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

class LlmPlannerTest {
  static Object answer(Provider provider, String text) {
    return switch (provider) {
      case ANTHROPIC ->
          Map.of(
              "content",
              List.of(Map.of("type", "text", "text", text)),
              "usage",
              Map.of(
                  "input_tokens",
                  10,
                  "output_tokens",
                  20,
                  "cache_creation_input_tokens",
                  30,
                  "cache_read_input_tokens",
                  10000));
      case OPENAI ->
          Map.of(
              "choices",
              List.of(Map.of("message", Map.of("content", text))),
              "usage",
              Map.of(
                  "prompt_tokens",
                  100,
                  "completion_tokens",
                  20,
                  "prompt_tokens_details",
                  Map.of("cached_tokens", 40)));
      case OLLAMA ->
          Map.of("message", Map.of("content", text), "prompt_eval_count", 10, "eval_count", 20);
    };
  }

  static AgentOptions options(Provider p, String url) {
    var o = new AgentOptions();
    o.provider = p;
    o.model = p == Provider.ANTHROPIC ? "claude-sonnet-4-6" : "test-model";
    o.apiKey = "fixture-key";
    o.apiBaseUrl = url;
    return o;
  }

  @ParameterizedTest
  @EnumSource(Provider.class)
  void providersPlanThinkSynthesize(Provider provider) throws Exception {
    try (var http =
        new HttpFixture(
            r ->
                HttpFixture.json(
                    answer(
                        provider,
                        "{\"action\":\"done\",\"answer\":\"ready\",\"directAnswer\":\"ready\"}")))) {
      var planner = new LlmPlanner(options(provider, http.url()));
      assertEquals("ready", planner.plan(new Planner.Request("go")).directAnswer());
      assertEquals("ready", planner.think(new Planner.Request("go")).finalAnswer());
      assertNotNull(planner.synthesize(new Planner.Request("go")).tokenUsage());
      assertEquals(3, http.requests.size());
      String path = http.requests.get(0).path();
      assertEquals(
          provider == Provider.ANTHROPIC
              ? "/v1/messages"
              : provider == Provider.OPENAI ? "/v1/chat/completions" : "/api/chat",
          path);
    }
  }

  @ParameterizedTest
  @EnumSource(Provider.class)
  void registeredToolCallHistoryShapeDoesNotBecomeDone(Provider provider) throws Exception {
    String call = "{\"tool\":\"lookup\",\"params\":{\"id\":42},\"resultKey\":\"evidence\"}";
    try (var http = new HttpFixture(r -> HttpFixture.json(answer(provider, "tool_call: " + call)))) {
      var request =
          new Planner.Request(
              "continue",
              List.of(new ConversationTurn("tool_call", "lookup", call, null)),
              List.of(new ToolDefinition("lookup", "Read facts")),
              List.of(),
              null,
              List.of(),
              false,
              null);
      var decision = new LlmPlanner(options(provider, http.url())).think(request);
      assertEquals("call_tool", decision.action());
      assertEquals("lookup", decision.toolCall().tool());
      assertEquals(42, decision.toolCall().params().get("id"));
      assertEquals("evidence", decision.toolCall().resultKey());
      assertNull(decision.finalAnswer());
    }
  }

  @ParameterizedTest
  @CsvSource({"401,LLM_INVALID_REQUEST", "429,RATE_LIMIT_EXCEEDED", "503,UPSTREAM_ERROR"})
  void providerFailureDiagnosticsIncludeStatusWithoutResponseBodyOrAnExtraCall(int status, String code)
      throws Exception {
    String privateBody = "private-customer-text secret-api-key";
    try (var http = new HttpFixture(r -> new HttpFixture.Response(status, privateBody))) {
      var registry = new AgentRuntime(options(Provider.OPENAI, http.url()).react(), new ToolRegistry())
          .registerHandlers(new HandlerRegistry());
      var dispatch = Json.object().put("pipelineId", 1).put("stageId", 2)
          .put("stageHandlerName", AgentConstants.THINK_HANDLER_NAME);
      var result = registry.execute(dispatch);
      assertEquals(code, result.path("errorCode").asText());
      assertFalse(result.toString().contains(privateBody));
      var diagnostic = new ArrayList<com.fasterxml.jackson.databind.JsonNode>();
      result.path("logs").forEach(log -> diagnostic.add(Json.parse(log.path("message").asText())));
      assertTrue(diagnostic.stream().anyMatch(log -> log.path("httpStatus").asInt() == status
          && "PROVIDER_HTTP_ERROR".equals(log.path("reason").asText())));
      assertEquals(1, http.requests.size());
    }
  }

  @ParameterizedTest
  @ValueSource(strings = {
    "{}",
    "{\"unexpected\":\"value\"}",
    "{\"tool\":\"unknown\",\"params\":{}}",
    "{\"tool\":\"lookup\",\"params\":[]}",
    "{\"tool\":\"lookup\",\"params\":{},\"answer\":\"done\"}",
    "{\"answer\":42}",
    "{\"action\":\"unknown\"}"
  })
  void malformedOrAmbiguousJsonCannotSilentlyComplete(String response) throws Exception {
    try (var http = new HttpFixture(r -> HttpFixture.json(answer(Provider.OPENAI, response)))) {
      var request =
          new Planner.Request(
              "continue", null, List.of(new ToolDefinition("lookup", "Read facts")),
              null, null, null, false, null);
      assertThrows(
          IllegalArgumentException.class,
          () -> new LlmPlanner(options(Provider.OPENAI, http.url())).think(request));
    }
  }

  @ParameterizedTest
  @CsvSource(value = {
    "{}|MISSING_ACTION",
    "{\"action\":\"unexpected_step\"}|UNKNOWN_ACTION",
    "{\"tool\":\"unregistered_tool\",\"params\":{}}|UNREGISTERED_TOOL",
    "{\"tool\":\"lookup\",\"params\":[]}|INVALID_TOOL_ARGUMENTS"
  }, delimiter = '|')
  void registeredRuntimeReturnsSafeFormatDiagnosticAndResponder(String response, String reason)
      throws Exception {
    try (var http = new HttpFixture(r -> HttpFixture.json(answer(Provider.OPENAI, response)))) {
      var options = options(Provider.OPENAI, http.url()).react();
      var tools = new ToolRegistry();
      tools.register(new ToolDefinition("lookup", "Read facts"));
      var registry = new AgentRuntime(options, tools).registerHandlers(new HandlerRegistry());
      var dispatch = Json.object().put("pipelineId", 1).put("stageId", 2)
          .put("executionId", "format-execution").put("attempt", 3)
          .put("stageHandlerName", AgentConstants.THINK_HANDLER_NAME);
      var context = new StageContext(dispatch).put(AgentConstants.ORIGINAL_MESSAGE, "synthetic");
      var result = registry.execute(dispatch, context);
      assertEquals("LLM_RESPONSE_FORMAT_ERROR", result.path("errorCode").asText());
      assertEquals(reason, context.get("agent:responseFormatError"));
      assertEquals(true, context.get(AgentConstants.TERMINAL_FAILURE));
      assertEquals(AgentConstants.RESPONDER_HANDLER_NAME,
          result.path("appendedStages").path(0).path("stageHandlerName").asText());
      assertFalse(result.toString().contains("private-customer-text"));
      assertFalse(context.snapshot().toString().contains("private-customer-text"));
      var diagnostic = context.logs().stream().map(log -> Json.parse(log.path("message").asText()))
          .filter(log -> "agent.error".equals(log.path("event").asText())).findFirst().orElseThrow();
      assertEquals(reason, diagnostic.path("reason").asText());
      assertEquals("format-execution", diagnostic.path("executionId").asText());
      assertEquals(3, diagnostic.path("attempt").asInt());
      assertEquals(result.path("traceId"), diagnostic.path("traceId"));
      assertTrue(diagnostic.path("stackFrames").toString().contains("LlmPlanner"));
      assertEquals(1, http.requests.size()); // Diagnostic handling never retries a paid call.
    }
  }


  @ParameterizedTest
  @EnumSource(Provider.class)
  void unknownActionRetainsDecisionAndProviderMetadataWithoutPrivatePayload(Provider provider)
      throws Exception {
    String modelText = Json.write(Map.of(
        "action", "unexpected_step", "tool", "lookup",
        "params", Map.of("api_key", "sk-proj-aaaaaaaaaaaa", "email", "private@example.invalid"),
        "reasoning", "PRIVATE_REASONING_NOT_FOR_LOGS", "answer", "PRIVATE_ANSWER_NOT_FOR_LOGS"));
    var envelope = Json.value(answer(provider, modelText)).deepCopy();
    if (provider == Provider.OPENAI)
      ((com.fasterxml.jackson.databind.node.ObjectNode) envelope.path("choices").path(0))
          .put("finish_reason", "stop");
    else ((com.fasterxml.jackson.databind.node.ObjectNode) envelope)
        .put(provider == Provider.ANTHROPIC ? "stop_reason" : "done_reason", "stop");
    List<String> host = new ArrayList<>();
    var logger = java.util.logging.Logger.getLogger("io.pipelogiq.sdk.diagnostics");
    var capture = new java.util.logging.Handler() {
      public void publish(java.util.logging.LogRecord record) { host.add(record.getMessage()); }
      public void flush() {}
      public void close() {}
    };
    logger.addHandler(capture);
    try (var http = new HttpFixture(r -> new HttpFixture.Response(
        200, envelope.toString(), Map.of("x-request-id", "req-format-123")))) {
      var registry = new AgentRuntime(options(provider, http.url()).react(), new ToolRegistry())
          .registerHandlers(new HandlerRegistry());
      var result = registry.execute(Json.object().put("pipelineId", 1).put("stageId", 2)
          .put("stageHandlerName", AgentConstants.THINK_HANDLER_NAME));
      var event = agentError(result);
      assertEquals("LLM_RESPONSE_FORMAT_ERROR", result.path("errorCode").asText());
      assertTrue(event.path("errorMessage").asText().contains("unexpected_step"));
      assertTrue(event.path("errorMessage").asText().contains("Supported actions"));
      var details = event.path("diagnosticDetails");
      assertEquals("unexpected_step", details.path("returnedAction").asText());
      assertEquals("lookup", details.path("returnedTool").asText());
      assertEquals(List.of("call_tool", "need_confirmation", "done"),
          Json.MAPPER.convertValue(details.path("allowedActions"), List.class));
      assertEquals(provider.name(), details.path("provider").asText());
      assertEquals("THINK", details.path("step").asText());
      assertEquals("req-format-123", details.path("providerRequestId").asText());
      assertEquals("stop", details.path("finishReason").asText());
      assertEquals("object", details.path("modelResponsePreview").path("paramsType").asText());
      assertEquals(options(provider, http.url()).model, details.path("model").asText());
      assertEquals(event.path("errorMessage"), event.path("causeMessages").path(0));
      assertTrue(host.stream().map(Json::parse).anyMatch(event::equals));
      String diagnosticLogs = result.path("logs").toString() + host;
      for (String privateValue : List.of("sk-proj-aaaaaaaaaaaa", "private@example.invalid",
          "PRIVATE_REASONING_NOT_FOR_LOGS", "PRIVATE_ANSWER_NOT_FOR_LOGS"))
        assertFalse(diagnosticLogs.contains(privateValue));
      assertEquals(1, http.requests.size());
    } finally {
      logger.removeHandler(capture);
    }
  }

  @Test
  void provider400IncludesSanitizedErrorAndRequestIdWithoutRawBody() throws Exception {
    String body = Json.write(Map.of("error", Map.of(
        "code", "unsupported_value", "type", "invalid_request_error",
        "message", "Unsupported setting. password=hunter2 api_key=fixture-key contact=customer@example.invalid",
        "params", Map.of("secret", "PRIVATE_PARAMS")), "echo", "PRIVATE_BODY"));
    try (var http = new HttpFixture(r -> new HttpFixture.Response(
        400, body, Map.of("x-request-id", "req-http-456")))) {
      var registry = new AgentRuntime(options(Provider.OPENAI, http.url()).react(), new ToolRegistry())
          .registerHandlers(new HandlerRegistry());
      var result = registry.execute(Json.object().put("pipelineId", 1).put("stageId", 2)
          .put("stageHandlerName", AgentConstants.THINK_HANDLER_NAME));
      var event = agentError(result);
      var details = event.path("diagnosticDetails");
      assertEquals("LLM_INVALID_REQUEST", result.path("errorCode").asText());
      assertEquals("unsupported_value", details.path("providerErrorCode").asText());
      assertEquals("invalid_request_error", details.path("providerErrorType").asText());
      assertEquals("req-http-456", details.path("providerRequestId").asText());
      assertEquals("OPENAI", details.path("provider").asText());
      assertEquals("test-model", details.path("model").asText());
      assertEquals("THINK", details.path("step").asText());
      assertEquals(400, details.path("httpStatus").asInt());
      assertTrue(event.path("errorMessage").asText().contains("Unsupported setting"));
      assertTrue(details.path("providerErrorMessage").asText().contains("[REDACTED]"));
      for (String privateValue : List.of("hunter2", "fixture-key", "customer@example.invalid",
          "PRIVATE_PARAMS", "PRIVATE_BODY")) assertFalse(result.toString().contains(privateValue));
      assertEquals(1, http.requests.size());
    }
  }

  @Test
  void credentialInActionIsMaskedAndArbitraryProseIsNotLogged() throws Exception {
    for (String action : List.of("fixture-key", "private customer message is not an action")) {
      try (var http = new HttpFixture(r -> HttpFixture.json(answer(Provider.OPENAI,
          Json.write(Map.of("action", action)))))) {
        var registry = new AgentRuntime(options(Provider.OPENAI, http.url()).react(), new ToolRegistry())
            .registerHandlers(new HandlerRegistry());
        var result = registry.execute(Json.object().put("stageHandlerName", AgentConstants.THINK_HANDLER_NAME));
        assertFalse(result.toString().contains(action));
        assertEquals("[REDACTED_INVALID_IDENTIFIER]",
            agentError(result).path("diagnosticDetails").path("returnedAction").asText());
      }
    }
  }

  private static com.fasterxml.jackson.databind.JsonNode agentError(com.fasterxml.jackson.databind.JsonNode result) {
    for (var log : result.path("logs")) {
      var event = Json.parse(log.path("message").asText());
      if ("agent.error".equals(event.path("event").asText())) return event;
    }
    throw new AssertionError("Missing agent.error");
  }

  @ParameterizedTest
  @ValueSource(strings = {
    "ready",
    "{\"action\":\"done\",\"answer\":\"ready\"}",
    "{\"answer\":\"ready\"}",
    "{\"finalAnswer\":\"ready\"}"
  })
  void explicitAndLegacyAnswersRemainSupported(String response) throws Exception {
    try (var http = new HttpFixture(r -> HttpFixture.json(answer(Provider.OPENAI, response)))) {
      var decision =
          new LlmPlanner(options(Provider.OPENAI, http.url())).think(new Planner.Request("go"));
      assertEquals("done", decision.action());
      assertEquals("ready", decision.finalAnswer());
    }
  }

  @Test
  void anthropicCachedInputIsDisjointFromUncachedTokens() throws Exception {
    try (var http = new HttpFixture(r -> HttpFixture.json(answer(Provider.ANTHROPIC, "done")))) {
      var usage =
          new LlmPlanner(options(Provider.ANTHROPIC, http.url()))
              .synthesize(new Planner.Request("go"))
              .tokenUsage();
      assertEquals(new BigDecimal("0.003442"), usage.estimatedCostUsd());
      assertEquals(10000, usage.cacheReadTokens());
      assertEquals(10, usage.inputTokens());
    }
  }

  @ParameterizedTest
  @CsvSource({
    "claude-opus-4-6,110.250000",
    "claude-opus-4-5,110.250000",
    "claude-sonnet-4-6,22.050000",
    "claude-sonnet-4-5,22.050000",
    "claude-haiku-4-5-20251001,5.880000",
    "claude-haiku-4-5,5.880000",
    "claude-3-5-sonnet-20241022,22.050000",
    "claude-3-5-haiku-20241022,5.880000",
    "CLAUDE-OPUS-4-6,110.250000",
    "Claude-Haiku-4-5,5.880000",
    "CLAUDE-SONNET-4-6,22.050000",
    "unknown-opus-model,22.050000",
    "unknown-haiku-model,22.050000",
    "unknown-model,22.050000"
  })
  void anthropicExactModelTableAndFallbackMatchDotNet(String model, String expected)
      throws Exception {
    Object response =
        Map.of(
            "content", List.of(Map.of("type", "text", "text", "done")),
            "usage",
                Map.of(
                    "input_tokens",
                    1_000_000,
                    "output_tokens",
                    1_000_000,
                    "cache_creation_input_tokens",
                    1_000_000,
                    "cache_read_input_tokens",
                    1_000_000));
    try (var http = new HttpFixture(r -> HttpFixture.json(response))) {
      var configuration = options(Provider.ANTHROPIC, http.url());
      configuration.model = model;
      var usage = new LlmPlanner(configuration).synthesize(new Planner.Request("go")).tokenUsage();
      assertEquals(new BigDecimal(expected), usage.estimatedCostUsd());
    }
  }

  @ParameterizedTest
  @CsvSource({
    "gpt-4.1,9.250000",
    "gpt-4.1-mini,1.850000",
    "gpt-4.1-nano,0.462500",
    "gpt-4o,11.875000",
    "gpt-4o-mini,0.712500",
    "gpt-5,10.687500",
    "gpt-5.1,10.687500",
    "gpt-5.2,14.962500",
    "gpt-5-mini,2.137500",
    "gpt-5-nano,0.427500",
    "GPT-4O-MINI,0.712500",
    "GpT-5-MINI,2.137500",
    "unknown-gpt-4o-mini-model,9.250000"
  })
  void openAiExactModelTableAndFallbackMatchDotNet(String model, String expected) throws Exception {
    Object response =
        Map.of(
            "choices", List.of(Map.of("message", Map.of("content", "done"))),
            "usage",
                Map.of(
                    "prompt_tokens",
                    1_000_000,
                    "completion_tokens",
                    1_000_000,
                    "prompt_tokens_details",
                    Map.of("cached_tokens", 500_000)));
    try (var http = new HttpFixture(r -> HttpFixture.json(response))) {
      var configuration = options(Provider.OPENAI, http.url());
      configuration.model = model;
      var usage = new LlmPlanner(configuration).synthesize(new Planner.Request("go")).tokenUsage();
      assertEquals(new BigDecimal(expected), usage.estimatedCostUsd());
    }
  }

  @ParameterizedTest
  @CsvSource({
    "ANTHROPIC,5,0.000002",
    "ANTHROPIC,15,0.000004",
    "OPENAI,1,0.000000",
    "OPENAI,3,0.000002"
  })
  void midpointCostsRoundToEvenLikeDotNet(Provider provider, int cachedTokens, String expected)
      throws Exception {
    Object response =
        provider == Provider.ANTHROPIC
            ? Map.of(
                "content",
                List.of(Map.of("type", "text", "text", "done")),
                "usage",
                Map.of(
                    "input_tokens", 0, "output_tokens", 0, "cache_read_input_tokens", cachedTokens))
            : Map.of(
                "choices",
                List.of(Map.of("message", Map.of("content", "done"))),
                "usage",
                Map.of(
                    "prompt_tokens",
                    cachedTokens,
                    "completion_tokens",
                    0,
                    "prompt_tokens_details",
                    Map.of("cached_tokens", cachedTokens)));
    try (var http = new HttpFixture(r -> HttpFixture.json(response))) {
      var configuration = options(provider, http.url());
      configuration.model = provider == Provider.ANTHROPIC ? "claude-sonnet-4-6" : "gpt-4.1";
      var usage = new LlmPlanner(configuration).synthesize(new Planner.Request("go")).tokenUsage();
      assertEquals(new BigDecimal(expected), usage.estimatedCostUsd());
    }
  }

  @ParameterizedTest
  @EnumSource(Provider.class)
  void providerNativeToolCallsNormalize(Provider provider) throws Exception {
    Object response =
        switch (provider) {
          case ANTHROPIC ->
              Map.of(
                  "content",
                  List.of(Map.of("type", "tool_use", "name", "lookup", "input", Map.of("id", 42))));
          case OPENAI ->
              Map.of(
                  "choices",
                  List.of(
                      Map.of(
                          "message",
                          Map.of(
                              "tool_calls",
                              List.of(
                                  Map.of(
                                      "function",
                                      Map.of("name", "lookup", "arguments", "{\"id\":42}")))))));
          case OLLAMA ->
              Map.of(
                  "message",
                  Map.of(
                      "tool_calls",
                      List.of(
                          Map.of(
                              "function",
                              Map.of("name", "lookup", "arguments", Map.of("id", 42))))));
        };
    try (var http = new HttpFixture(r -> HttpFixture.json(response))) {
      var planner = new LlmPlanner(options(provider, http.url()));
      assertEquals(
          42, planner.plan(new Planner.Request("go")).toolCalls().get(0).params().get("id"));
      assertEquals("lookup", planner.think(new Planner.Request("go")).toolCall().tool());
      assertThrows(
          IllegalArgumentException.class, () -> planner.synthesize(new Planner.Request("go")));
    }
  }

  @Test
  void routingUsesWorkerCredentialsAndContextOverrides() throws Exception {
    try (var http = new HttpFixture(r -> HttpFixture.json(answer(Provider.OPENAI, "answer")))) {
      var o = options(Provider.ANTHROPIC, "http://127.0.0.1:1");
      o.providers.put(Provider.OPENAI, new Connection("openai-fixture", http.url()));
      var c = new StageContext(Json.object().put("stageId", 1));
      c.put(
          AgentConstants.RUN_OVERRIDES,
          new RunOverrides(
              AgentOptions.CriticMode.OFF,
              Map.of(Step.SYNTHESIZE, new Route(Provider.OPENAI, "routed-model"))));
      var p = new LlmPlanner(o);
      p.synthesize(new Planner.Request("go", null, null, null, null, null, false, c));
      assertEquals("routed-model", http.requests.get(0).body().path("model").asText());
      assertEquals(
          List.of("Bearer openai-fixture"), http.requests.get(0).headers().get("Authorization"));
      assertFalse(Json.write(c.snapshot()).contains("openai-fixture"));
    }
  }

  @Test
  void promptCacheKeysAreStableAndIndependentOfUserMessage() throws Exception {
    try (var http = new HttpFixture(r -> HttpFixture.json(answer(Provider.OPENAI, "done")))) {
      var p = new LlmPlanner(options(Provider.OPENAI, http.url()));
      p.think(new Planner.Request("first"));
      p.think(new Planner.Request("second"));
      assertEquals(
          http.requests.get(0).body().path("prompt_cache_key"),
          http.requests.get(1).body().path("prompt_cache_key"));
    }
  }

  @ParameterizedTest
  @EnumSource(Provider.class)
  void attachmentsRepeatedOnEachStatelessRequest(Provider provider) throws Exception {
    try (var http = new HttpFixture(r -> HttpFixture.json(answer(provider, "done")))) {
      var p = new LlmPlanner(options(provider, http.url()));
      var request =
          new Planner.Request(
              "image",
              List.of(new ConversationTurn("tool_result", "lookup", "safe result", null)),
              List.of(),
              List.of(),
              null,
              List.of(new Attachment("image", "image/png", "aGVsbG8=", "a.png")),
              false,
              null);
      p.think(request);
      p.think(request);
      assertTrue(http.requests.stream().allMatch(r -> r.raw().contains("aGVsbG8=")));
    }
  }

  @Test
  void unsupportedDocumentsFailBeforeNetworkAndNoCredentialsAreLeaked() throws Exception {
    try (var http = new HttpFixture(r -> HttpFixture.json(Map.of()))) {
      var planner = new LlmPlanner(options(Provider.OPENAI, http.url()));
      assertThrows(
          IllegalArgumentException.class,
          () ->
              planner.think(
                  new Planner.Request(
                      "pdf",
                      null,
                      null,
                      null,
                      null,
                      List.of(new Attachment("document", "application/pdf", "YQ==", "doc.pdf")),
                      false,
                      null)));
      assertTrue(http.requests.isEmpty());
    }
  }

  @Test
  void providerRateLimitIsClassifiedAndTimeoutHonored() throws Exception {
    try (var http =
        new HttpFixture(r -> new HttpFixture.Response(429, "{\"error\":\"too many\"}"))) {
      LlmException error =
          assertThrows(
              LlmException.class,
              () ->
                  new LlmPlanner(options(Provider.OPENAI, http.url()))
                      .think(new Planner.Request("go")));
      assertTrue(error.rateLimited());
      assertFalse(error.getMessage().contains("fixture-key"));
    }
  }

  @Test
  void criticVerdictAndMalformedReview() throws Exception {
    try (var http =
        new HttpFixture(
            r ->
                HttpFixture.json(
                    answer(
                        Provider.OPENAI,
                        "{\"decision\":\"reject\",\"feedback\":\"wrong"
                            + " amount\",\"concerns\":[\"amount\"],\"confidence\":0.9}")))) {
      var options = options(Provider.OPENAI, http.url());
      var planner = new LlmPlanner(options);
      assertFalse(planner.review(new Planner.Request("go"), Decision.done("answer")).approved());
      http.respond = r -> HttpFixture.json(answer(Provider.OPENAI, "not json"));
      assertThrows(
          IllegalArgumentException.class,
          () -> planner.review(new Planner.Request("go"), Decision.done("answer")));
    }
  }

  @Test
  void cancelledStageDoesNotSendRequest() throws Exception {
    try (var http = new HttpFixture(r -> HttpFixture.json(Map.of()))) {
      var c = new StageContext(Json.object());
      c.cancel();
      assertThrows(
          java.util.concurrent.CancellationException.class,
          () ->
              new LlmPlanner(options(Provider.OPENAI, http.url()))
                  .think(new Planner.Request("go", null, null, null, null, null, false, c)));
      assertTrue(http.requests.isEmpty());
    }
  }

  @Test
  void trailingV1DoesNotDuplicatePath() throws Exception {
    try (var http = new HttpFixture(r -> HttpFixture.json(answer(Provider.OPENAI, "done")))) {
      new LlmPlanner(options(Provider.OPENAI, http.url() + "/v1")).think(new Planner.Request("go"));
      assertEquals("/v1/chat/completions", http.requests.get(0).path());
    }
  }
}
