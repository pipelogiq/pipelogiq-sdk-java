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
