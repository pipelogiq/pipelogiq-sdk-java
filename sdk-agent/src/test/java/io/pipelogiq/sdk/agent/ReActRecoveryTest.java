package io.pipelogiq.sdk.agent;

import static io.pipelogiq.sdk.agent.AgentConstants.*;
import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.JsonNode;
import io.pipelogiq.sdk.agent.llm.*;
import io.pipelogiq.sdk.agent.model.*;
import io.pipelogiq.sdk.agent.tools.*;
import io.pipelogiq.sdk.core.Json;
import io.pipelogiq.sdk.core.execution.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class ReActRecoveryTest {
  private static final String ORIGINAL = "Handle this case once";

  private static com.fasterxml.jackson.databind.node.ObjectNode dispatch() {
    return Json.object().put("pipelineId", 1).put("stageId", 2)
        .put("stageHandlerName", THINK_HANDLER_NAME);
  }

  private static StageContext context() {
    return new StageContext(dispatch()).put(ORIGINAL_MESSAGE, ORIGINAL);
  }

  private static Planner planner(java.util.function.Function<Planner.Request, Decision> think) {
    return new Planner() {
      public Plan plan(Request request) { throw new AssertionError("Unexpected plan"); }
      public Decision think(Request request) { return think.apply(request); }
      public TextResult synthesize(Request request) { return new TextResult("done"); }
    };
  }

  private static AgentOptions options(HttpFixture http) {
    var options = LlmPlannerTest.options(Provider.OPENAI, http.url()).react();
    options.strictThinkProtocol = true;
    options.maxResponseFormatRetries = 2;
    return options;
  }

  @Test
  void availabilityChangesAfterCompletedToolWithoutInvokingExecutionPolicyForDiscovery() throws Exception {
    var calls = new AtomicInteger();
    var policyCalls = new AtomicInteger();
    var planned = new AtomicInteger();
    var tools = new ToolRegistry()
        .register(new ToolDefinition("load_case", "Read case"), (params, context) -> {
          calls.incrementAndGet();
          context.put("loaded", true);
          return NativeTool.Output.success("case loaded");
        })
        .register(new ToolDefinition("inspect_case", "Inspect facts"));
    var runtime = new AgentRuntime(new AgentOptions().react(), planner(request -> {
      if (planned.getAndIncrement() == 0)
        assertEquals(List.of("load_case"), request.tools().stream().map(tool -> tool.name).toList());
      else {
        assertEquals(List.of("inspect_case"), request.tools().stream().map(tool -> tool.name).toList());
        assertEquals(1, policyCalls.get());
      }
      return Decision.call(new ToolCall("load_case", Map.of("id", 42)));
    }), tools).withoutSessionHistory()
        .toolAvailability((tool, context) -> Boolean.TRUE.equals(context.get("loaded"))
            ? tool.name.equals("inspect_case") : tool.name.equals("load_case"))
        .policy((tool, parameters, context) -> {
          policyCalls.incrementAndGet();
          assertEquals(42, parameters.get("id"));
          return true;
        });
    var context = context();
    var first = runtime.think(context).toJson(context);
    assertEquals(TOOL_HANDLER_NAME, first.path("appendedStages").path(0).path("stageHandlerName").asText());
    assertEquals(0, policyCalls.get());
    runtime.tool(Json.object().put("toolName", "load_case").set("params", Json.value(Map.of("id", 42))), context);
    var repeated = runtime.think(context).toJson(context);
    assertEquals(1, repeated.path("appendedStages").size());
    assertEquals(THINK_HANDLER_NAME, repeated.path("appendedStages").path(0).path("stageHandlerName").asText());
    assertTrue(Json.write(context.get(CONVERSATION_HISTORY)).contains("availability_feedback"));
    // Even a stale queued stage is checked again against current state.
    runtime.tool(Json.object().put("toolName", "load_case"), context);
    assertEquals(1, calls.get());
    assertEquals(1, policyCalls.get());
  }

  @Test
  void defaultAvailabilityRetainsAllRegisteredTools() throws Exception {
    var tools = new ToolRegistry().register(new ToolDefinition("load_case", "Read case"));
    var runtime = new AgentRuntime(new AgentOptions().react(), planner(request -> {
      assertEquals(1, request.tools().size());
      return Decision.call(new ToolCall("load_case", Map.of()));
    }), tools);
    var context = context().put("loaded", true);
    assertEquals(TOOL_HANDLER_NAME, runtime.think(context).toJson(context)
        .path("appendedStages").path(0).path("stageHandlerName").asText());
  }

  @Test
  void malformedDecisionsRecoverDurablyWithFeedbackAndAccountForRejectedUsage() throws Exception {
    var replies = new ArrayDeque<>(List.of("{\"action\":\"unexpected_step\"}",
        "{invalid json", "{\"action\":\"done\",\"answer\":\"ready\"}"));
    var events = new ArrayList<Map<String, Object>>();
    try (var http = new HttpFixture(request -> HttpFixture.json(
        LlmPlannerTest.answer(Provider.OPENAI, replies.removeFirst())))) {
      var runtime = new AgentRuntime(options(http), new ToolRegistry()).withoutSessionHistory()
          .observer((name, details) -> { if (name.equals("response_format_retry")) events.add(details); });
      var registry = runtime.registerHandlers(new HandlerRegistry());
      var context = context();
      for (int attempt = 0; attempt < 2; attempt++) {
        var rejected = registry.execute(dispatch(), context);
        assertTrue(rejected.path("isSuccess").asBoolean());
        assertEquals(THINK_HANDLER_NAME,
            rejected.path("appendedStages").path(0).path("stageHandlerName").asText());
        assertNull(context.get(TERMINAL_FAILURE));
      }
      var recovered = registry.execute(dispatch(), context);
      assertTrue(recovered.path("isSuccess").asBoolean());
      assertEquals(RESPONDER_HANDLER_NAME,
          recovered.path("appendedStages").path(0).path("stageHandlerName").asText());
      assertEquals(2, context.get(RESPONSE_FORMAT_RETRY_COUNT));
      assertEquals(3, context.get(THINK_STEP_COUNT));
      assertEquals(3, context.get(SESSION_LLM_CALL_COUNT));
      assertEquals(300, ((Number) context.get(SESSION_TOTAL_INPUT_TOKENS)).intValue());
      assertNull(context.get(RESPONSE_FORMAT_ERROR));
      assertEquals(2, events.size());
      assertEquals(1, events.get(0).get("retryCount"));
      assertEquals(2, events.get(1).get("retryCount"));
      for (int index = 1; index < http.requests.size(); index++) {
        var messages = http.requests.get(index).body().path("messages");
        assertTrue(messages.path(messages.size() - 1).path("content").asText().startsWith("format_feedback:"));
        int originalCount = 0;
        for (var message : messages)
          if (ORIGINAL.equals(message.path("content").asText())) originalCount++;
        assertEquals(1, originalCount);
      }
      assertEquals(3, http.requests.size());
    }
  }

  @Test
  void recoveryLimitStopsWithoutExecutingUnknownActions() throws Exception {
    try (var http = new HttpFixture(request -> HttpFixture.json(
        LlmPlannerTest.answer(Provider.OPENAI, "{\"action\":\"unexpected_step\"}")))) {
      var tools = new ToolRegistry().register(new ToolDefinition("load_case", "Read case"),
          (params, context) -> { throw new AssertionError("Invalid action must not execute a tool"); });
      var registry = new AgentRuntime(options(http), tools).registerHandlers(new HandlerRegistry());
      var context = context();
      registry.execute(dispatch(), context);
      registry.execute(dispatch(), context);
      var terminal = registry.execute(dispatch(), context);
      assertEquals("LLM_RESPONSE_FORMAT_ERROR", terminal.path("errorCode").asText());
      assertEquals(true, context.get(TERMINAL_FAILURE));
      assertEquals(2, context.get(RESPONSE_FORMAT_RETRY_COUNT));
      assertEquals(3, http.requests.size());
      assertEquals(RESPONDER_HANDLER_NAME,
          terminal.path("appendedStages").path(0).path("stageHandlerName").asText());
    }
  }

  @Test
  void thinkLimitAlsoBoundsFormatRecovery() throws Exception {
    try (var http = new HttpFixture(request -> HttpFixture.json(
        LlmPlannerTest.answer(Provider.OPENAI, "not JSON")))) {
      var options = options(http);
      options.maxThinkSteps = 1;
      var context = context();
      var registry = new AgentRuntime(options, new ToolRegistry()).registerHandlers(new HandlerRegistry());
      var result = registry.execute(dispatch(), context);
      assertEquals("LLM_RESPONSE_FORMAT_ERROR", result.path("errorCode").asText());
      assertEquals(1, http.requests.size());
      assertEquals(1, context.get(THINK_STEP_COUNT));
      assertNull(context.get(RESPONSE_FORMAT_RETRY_COUNT));
    }
  }

  @Test
  void terminalCriticFailureExplainsTheLastRejection() throws Exception {
    var options = new AgentOptions();
    options.maxCriticRejections = 0;
    options.criticFailOpen = false;
    var runtime = new AgentRuntime(options, planner(request -> Decision.done("unused")), new ToolRegistry())
        .critic((request, proposal) -> CriticVerdict.reject("Booking edit is outside financial scope; password=private-value"));
    var context = context().put(PENDING_PROPOSAL, Decision.call(new ToolCall("financial", Map.of())));
    var result = runtime.review(context).toJson(context);
    assertEquals("CRITIC_REJECTED", result.path("errorCode").asText());
    assertTrue(result.toString().contains("Booking edit is outside financial scope"));
    assertFalse(result.toString().contains("private-value"));
  }
  @Test
  void malformedPaidCriticPreservesUsageAndOpenAiReceivesOutputLimit() throws Exception {
    try (var http = new HttpFixture(request -> HttpFixture.json(
        LlmPlannerTest.answer(Provider.OPENAI, "{not-json")))) {
      var options = options(http);
      options.maxOutputTokens = 512;
      options.criticFailOpen = false;
      options.criticRoute = new Route(Provider.OPENAI, "test-model");
      var runtime = new AgentRuntime(options, new ToolRegistry());
      var context = context().put(PENDING_PROPOSAL, Decision.done("proposed"));
      var result = runtime.review(context).toJson(context);
      assertEquals("CRITIC_UNAVAILABLE", result.path("errorCode").asText());
      assertEquals(1, context.get(SESSION_LLM_CALL_COUNT));
      assertEquals(100, ((Number) context.get(SESSION_TOTAL_INPUT_TOKENS)).intValue());
      assertEquals(20, ((Number) context.get(SESSION_TOTAL_OUTPUT_TOKENS)).intValue());
      assertEquals(512, http.requests.get(0).body().path("max_completion_tokens").asInt());
      assertFalse(http.requests.get(0).body().has("max_tokens"));
      assertEquals(1, http.requests.size());
    }
  }

}
