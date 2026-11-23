package io.pipelogiq.sdk.agent;

import static org.junit.jupiter.api.Assertions.*;
import io.pipelogiq.sdk.agent.llm.*;
import io.pipelogiq.sdk.agent.model.*;
import io.pipelogiq.sdk.agent.tools.*;
import io.pipelogiq.sdk.core.Json;
import java.util.*;
import org.junit.jupiter.api.Test;

class LlmHistoryTest {
  @Test
  void nativeCallAndResultUseMatchingProviderIdsAndFeedbackRemainsLast() throws Exception {
    var firstResponse = Map.of("choices", List.of(Map.of("message", Map.of("tool_calls", List.of(
        Map.of("id", "call_provider_123", "type", "function", "function",
            Map.of("name", "lookup", "arguments", "{\"id\":42}")))))));
    try (var http = new HttpFixture(request -> HttpFixture.json(firstResponse))) {
      var options = LlmPlannerTest.options(Provider.OPENAI, http.url());
      options.strictThinkProtocol = true;
      var planner = new LlmPlanner(options);
      var decision = planner.think(new Planner.Request("go"));
      assertEquals("call_provider_123", Json.parse(decision.rawDecisionJson()).path("toolCallId").asText());
      http.respond = request -> HttpFixture.json(LlmPlannerTest.answer(Provider.OPENAI,
          "{\"action\":\"done\",\"answer\":\"ready\"}"));
      var history = List.of(new ConversationTurn("user_message", null, "go", null),
          new ConversationTurn("tool_call", "lookup", decision.rawDecisionJson(), null),
          new ConversationTurn("tool_result", "lookup", "{\"found\":true}", null),
          new ConversationTurn("critic_feedback", null, "Lookup is complete. Choose a handler.", null));
      planner.think(new Planner.Request("go", history, List.of(new ToolDefinition("lookup", "Read")),
          null, null, null, false, null));
      var request = http.requests.get(1).body();
      var messages = request.path("messages");
      assertEquals(5, messages.size());
      assertEquals("go", messages.path(1).path("content").asText());
      assertEquals("assistant", messages.path(2).path("role").asText());
      assertEquals("call_provider_123", messages.path(2).path("tool_calls").path(0).path("id").asText());
      assertEquals("lookup", messages.path(2).path("tool_calls").path(0).path("function").path("name").asText());
      assertEquals("{\"id\":42}", messages.path(2).path("tool_calls").path(0).path("function").path("arguments").asText());
      assertEquals("tool", messages.path(3).path("role").asText());
      assertEquals("call_provider_123", messages.path(3).path("tool_call_id").asText());
      assertTrue(messages.path(4).path("content").asText().startsWith("critic_feedback:"));
      assertFalse(request.path("parallel_tool_calls").asBoolean(true));
      assertEquals("json_object", request.path("response_format").path("type").asText());
    }
  }

  @Test
  void legacyPairsGetUniqueStableIdsAndOrphanTurnsNeverCreateDanglingToolMessages() throws Exception {
    try (var http = new HttpFixture(request -> HttpFixture.json(LlmPlannerTest.answer(Provider.OPENAI, "done")))) {
      var planner = new LlmPlanner(LlmPlannerTest.options(Provider.OPENAI, http.url()));
      var history = List.of(new ConversationTurn("user_message", null, "go", null),
          new ConversationTurn("tool_result", "orphan", "old result", null),
          new ConversationTurn("tool_call", "lookup", "{\"tool\":\"lookup\",\"params\":{}}", null),
          new ConversationTurn("tool_result", "lookup", "first", null),
          new ConversationTurn("tool_call", "lookup", "{\"tool\":\"lookup\",\"params\":{}}", null),
          new ConversationTurn("tool_result", "lookup", "second", null),
          new ConversationTurn("tool_call", "pending", "{\"tool\":\"pending\",\"params\":{}}", null));
      var request = new Planner.Request("go", history, null, null, null, null, false, null);
      planner.think(request);
      planner.think(request);
      assertEquals(http.requests.get(0).body().path("messages"), http.requests.get(1).body().path("messages"));
      Set<String> ids = new HashSet<>();
      var messages = http.requests.get(0).body().path("messages");
      for (int index = 0; index < messages.size(); index++) {
        var message = messages.path(index);
        if (message.has("tool_calls")) {
          String id = message.path("tool_calls").path(0).path("id").asText();
          assertTrue(ids.add(id));
          assertEquals("tool", messages.path(index + 1).path("role").asText());
          assertEquals(id, messages.path(index + 1).path("tool_call_id").asText());
        }
      }
      assertEquals(2, ids.size());
      assertEquals("assistant", messages.path(messages.size() - 1).path("role").asText());
      assertFalse(messages.path(messages.size() - 1).has("tool_calls"));
    }
  }

  @Test
  void strictProtocolRejectsShorthandAndMultipleNativeActions() throws Exception {
    try (var http = new HttpFixture(request -> HttpFixture.json(LlmPlannerTest.answer(Provider.OPENAI, "{\"answer\":\"done\"}")))) {
      var options = LlmPlannerTest.options(Provider.OPENAI, http.url());
      options.strictThinkProtocol = true;
      var planner = new LlmPlanner(options);
      assertThrows(LlmFormatException.class, () -> planner.think(new Planner.Request("go")));
      http.respond = request -> HttpFixture.json(Map.of("choices", List.of(Map.of("message", Map.of("tool_calls", List.of(
          Map.of("id", "a", "function", Map.of("name", "lookup", "arguments", "{}")),
          Map.of("id", "b", "function", Map.of("name", "lookup", "arguments", "{}"))))))));
      var error = assertThrows(LlmFormatException.class, () -> planner.think(new Planner.Request("go")));
      assertEquals("Multiple tool calls in a single Think response", error.getMessage());
    }
  }
}
