package io.pipelogiq.sdk.agent;

import static org.junit.jupiter.api.Assertions.*;

import io.pipelogiq.sdk.agent.llm.*;
import io.pipelogiq.sdk.agent.model.Decision;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

class OpenAiReasoningOptionsTest {
  @ParameterizedTest
  @NullAndEmptySource
  @ValueSource(strings = {" ", "\t\n"})
  void omittedOrBlankEffortPreservesExistingOpenAiRequest(String effort) throws Exception {
    try (var http = new HttpFixture(request -> HttpFixture.json(LlmPlannerTest.answer(Provider.OPENAI, "done")))) {
      var options = LlmPlannerTest.options(Provider.OPENAI, http.url());
      options.openaiReasoningEffort = effort;
      new LlmPlanner(options).think(new Planner.Request("go"));
      assertFalse(http.requests.get(0).body().has("reasoning_effort"));
    }
  }

  @ParameterizedTest
  @ValueSource(strings = {"none", "minimal", "low", "medium", "high", "xhigh", "max", "future_effort"})
  void explicitEffortIsSentUnchangedWithoutModelSelectionOrFrozenCapabilityMatrix(String effort) throws Exception {
    try (var http = new HttpFixture(request -> HttpFixture.json(LlmPlannerTest.answer(Provider.OPENAI, "done")))) {
      var options = LlmPlannerTest.options(Provider.OPENAI, http.url());
      options.openaiReasoningEffort = effort;
      var planner = new LlmPlanner(options);
      planner.think(new Planner.Request("go"));
      assertEquals(effort, http.requests.get(0).body().path("reasoning_effort").asText());
      assertEquals("test-model", http.requests.get(0).body().path("model").asText());
      assertEquals(1, http.requests.size());
    }
  }

  @ParameterizedTest
  @EnumSource(value = Provider.class, names = {"ANTHROPIC", "OLLAMA"})
  void nonOpenAiRequestsNeverReceiveOpenAiReasoningEffort(Provider provider) throws Exception {
    try (var http = new HttpFixture(request -> HttpFixture.json(LlmPlannerTest.answer(provider, "done")))) {
      var options = LlmPlannerTest.options(provider, http.url());
      options.openaiReasoningEffort = "none";
      new LlmPlanner(options).think(new Planner.Request("go"));
      assertFalse(http.requests.get(0).body().has("reasoning_effort"));
    }
  }

  @Test
  void explicitOpenAiRouteAndCriticReceiveConfiguredTrimmedValue() throws Exception {
    try (var http = new HttpFixture(request -> HttpFixture.json(LlmPlannerTest.answer(Provider.OPENAI, "done")))) {
      var options = LlmPlannerTest.options(Provider.ANTHROPIC, "http://127.0.0.1:1");
      options.providers.put(Provider.OPENAI, new Connection("fixture", http.url()));
      options.routes.put(Step.THINK, new Route(Provider.OPENAI, "routed-test-model"));
      options.criticRoute = new Route(Provider.OPENAI, "critic-test-model");
      options.openaiReasoningEffort = " none ";
      var planner = new LlmPlanner(options);
      planner.think(new Planner.Request("go"));
      http.respond = request -> HttpFixture.json(LlmPlannerTest.answer(Provider.OPENAI,
          "{\"decision\":\"approve\",\"feedback\":\"fine\",\"concerns\":[]}"));
      planner.review(new Planner.Request("review"), Decision.done("done"));
      assertEquals(2, http.requests.size());
      for (var request : http.requests) assertEquals("none", request.body().path("reasoning_effort").asText());
      assertEquals("routed-test-model", http.requests.get(0).body().path("model").asText());
      assertEquals("critic-test-model", http.requests.get(1).body().path("model").asText());
    }
  }

  @Test
  void malformedEffortIsRejectedBeforeNetworkAndDoesNotEchoInput() throws Exception {
    try (var http = new HttpFixture(request -> { throw new AssertionError("No HTTP call expected"); })) {
      for (String effort : List.of("HIGH", "not an effort", "none\nsecret", "{\"value\":\"none\"}", "a".repeat(33))) {
        var options = LlmPlannerTest.options(Provider.OPENAI, http.url());
        options.openaiReasoningEffort = effort;
        var error = assertThrows(IllegalArgumentException.class, () -> new LlmPlanner(options));
        assertEquals("openaiReasoningEffort must be a short lowercase identifier", error.getMessage());
      }
      assertTrue(http.requests.isEmpty());
    }
  }
}
