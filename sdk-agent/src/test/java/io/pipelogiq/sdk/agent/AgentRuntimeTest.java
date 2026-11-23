package io.pipelogiq.sdk.agent;

import static org.junit.jupiter.api.Assertions.*;

import io.pipelogiq.sdk.agent.llm.*;
import io.pipelogiq.sdk.agent.model.*;
import io.pipelogiq.sdk.agent.store.*;
import io.pipelogiq.sdk.agent.tools.*;
import io.pipelogiq.sdk.core.*;
import io.pipelogiq.sdk.core.execution.*;
import java.math.BigDecimal;
import java.time.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.*;

class AgentRuntimeTest {
  static final Planner NEVER =
      new Planner() {
        public Plan plan(Request r) {
          throw new AssertionError("Unexpected planner call");
        }

        public Decision think(Request r) {
          throw new AssertionError("Unexpected thinker call");
        }

        public TextResult synthesize(Request r) {
          return new TextResult("synthesis");
        }
      };

  static StageContext context() {
    return new StageContext(Json.object().put("pipelineId", 1).put("stageId", 10))
        .put(AgentConstants.ORIGINAL_MESSAGE, "request")
        .put(AgentConstants.SESSION_ID, "session");
  }

  @Test
  void criticUnavailableFailClosedNeverExecutesProposal() throws Exception {
    var o = new AgentOptions().react();
    o.criticFailOpen = false;
    var runtime = new AgentRuntime(o, NEVER, new ToolRegistry());
    var c =
        context()
            .put(AgentConstants.PENDING_PROPOSAL, Decision.call(new ToolCall("write", Map.of())));
    var result = runtime.review(c).toJson(c);
    assertEquals("CRITIC_UNAVAILABLE", result.path("errorCode").asText());
    assertEquals(
        AgentConstants.RESPONDER_HANDLER_NAME,
        result.path("appendedStages").path(0).path("stageHandlerName").asText());
  }

  @Test
  void criticRejectsUntilCapThenClosedOrExplicitFailOpen() throws Exception {
    for (boolean failOpen : List.of(false, true)) {
      var o = new AgentOptions();
      o.maxCriticRejections = 0;
      o.criticFailOpen = failOpen;
      var runtime =
          new AgentRuntime(o, NEVER, new ToolRegistry())
              .critic((r, d) -> CriticVerdict.reject("bad"));
      var c = context().put(AgentConstants.PENDING_PROPOSAL, Decision.done("answer"));
      var result = runtime.review(c).toJson(c);
      assertEquals(failOpen, result.path("isSuccess").asBoolean());
      if (!failOpen) assertEquals("CRITIC_REJECTED", result.path("errorCode").asText());
    }
  }

  @Test
  void approvedBatchDoesNotAskModelToRegenerateMutations() throws Exception {
    var runtime =
        new AgentRuntime(
            new AgentOptions().react().confirmationRequired(), NEVER, new ToolRegistry());
    var c =
        context()
            .put(AgentConstants.APPROVAL_DECISION, true)
            .put(
                AgentConstants.PENDING_APPROVAL_MUTATIONS,
                List.of(new ToolCall("write", Map.of("id", 42))));
    var result = runtime.think(c).toJson(c);
    assertEquals(2, result.path("appendedStages").size());
    assertEquals(
        AgentConstants.TOOL_HANDLER_NAME,
        result.path("appendedStages").path(0).path("stageHandlerName").asText());
    assertEquals(
        AgentConstants.RESPONDER_HANDLER_NAME,
        result.path("appendedStages").path(1).path("stageHandlerName").asText());
    assertTrue(c.get(AgentConstants.APPROVAL_DECISION_CONSUMED, Boolean.class));
  }

  @Test
  void budgetWinsOverDirectAnswerAndEmitsWarningOnce() throws Exception {
    var o = new AgentOptions();
    o.maxInputTokensPerRun = 1;
    var events = new AtomicInteger();
    var runtime =
        new AgentRuntime(o, NEVER, new ToolRegistry())
            .observer(
                (n, d) -> {
                  if (n.equals("budget_exceeded")) events.incrementAndGet();
                });
    var c =
        context()
            .put(AgentConstants.SESSION_TOTAL_INPUT_TOKENS, 2)
            .put("agent:directAnswer", "happy answer");
    assertEquals("BUDGET_EXCEEDED", runtime.respond(c).toJson(c).path("errorCode").asText());
    runtime.respond(c);
    assertEquals(1, events.get());
    assertNotEquals("happy answer", c.get(AgentConstants.FINAL_RESPONSE));
  }

  @Test
  void loopGuardStillAppendsResponder() throws Exception {
    var runtime = new AgentRuntime(new AgentOptions().react(), NEVER, new ToolRegistry());
    var c = context().put(AgentConstants.TOOL_FAILURE_COUNT_PREFIX + "bad", 3);
    var result = runtime.think(c).toJson(c);
    assertEquals("TOOL_LOOP", result.path("errorCode").asText());
    assertEquals(1, result.path("appendedStages").size());
  }

  @Test
  void existingLifecycleObserverReceivesExecutionCorrelation() {
    var observed = new ArrayList<Map<String, Object>>();
    var tools = new ToolRegistry().register(new ToolDefinition("n", "native"),
        (params, context) -> NativeTool.Output.success("ok"));
    var registry = new AgentRuntime(new AgentOptions(), NEVER, tools)
        .observer((name, details) -> { if (name.equals("tool_executed")) observed.add(details); })
        .registerHandlers(new HandlerRegistry());
    var dispatch = Json.object().put("pipelineId", 5).put("stageId", 6)
        .put("executionId", "execution-7").put("attempt", 2)
        .put("stageHandlerName", AgentConstants.TOOL_HANDLER_NAME);
    dispatch.set("input", Json.object().put("toolName", "n"));
    var result = registry.execute(dispatch);
    assertTrue(result.path("isSuccess").asBoolean());
    assertEquals(1, observed.size());
    var event = observed.get(0);
    assertEquals(5L, event.get("pipelineId"));
    assertEquals(6L, event.get("stageId"));
    assertEquals("execution-7", event.get("executionId"));
    assertEquals(2, event.get("attempt"));
    assertEquals(result.path("traceId").asText(), event.get("traceId"));
    assertEquals(result.path("spanId").asText(), event.get("spanId"));
  }

  @Test
  void observerExceptionsDoNotChangeToolOutcome() throws Exception {
    var tools =
        new ToolRegistry()
            .register(new ToolDefinition("n", "native"), (p, c) -> NativeTool.Output.success("ok"));
    var runtime =
        new AgentRuntime(new AgentOptions(), NEVER, tools)
            .observer(
                (n, d) -> {
                  throw new IllegalStateException("observer outage");
                });
    var c = context();
    assertTrue(
        runtime
            .tool(Json.object().put("toolName", "n"), c)
            .toJson(c)
            .path("isSuccess")
            .asBoolean());
  }

  @Test
  void contextInjectionAndMemoryRecallReachPlanner() throws Exception {
    var memory = new InMemoryMemoryStore();
    memory.store(new MemoryEntry("session", "preference", "prefers metric units"));
    var o = new AgentOptions().react();
    o.contextInjectionKeys.put("tenant", "Tenant");
    var planner =
        new Planner() {
          public Plan plan(Request r) {
            return Plan.answer("done");
          }

          public TextResult synthesize(Request r) {
            return new TextResult("done");
          }

          public Decision think(Request r) {
            assertTrue(r.systemPrompt().contains("Tenant = north"));
            assertTrue(r.systemPrompt().contains("prefers metric units"));
            return Decision.done("done");
          }
        };
    var c = context().put("tenant", "north");
    new AgentRuntime(o, planner, new ToolRegistry()).memory(memory).think(c);
  }

  @Test
  void structuredOutputIncludesOperationAndUsage() throws Exception {
    var p =
        new Planner() {
          public Plan plan(Request r) {
            return new Plan(
                List.of(),
                "answer",
                new Usage("fixture", "fixture", 7, 3, 0, 0, new BigDecimal("0.01")));
          }

          public Decision think(Request r) {
            return Decision.done("done");
          }

          public TextResult synthesize(Request r) {
            return new TextResult("done");
          }
        };
    var registry =
        new AgentRuntime(new AgentOptions(), p, new ToolRegistry())
            .registerHandlers(new HandlerRegistry());
    var dispatch =
        Json.object()
            .put("pipelineId", 1)
            .put("stageId", 2)
            .put("stageHandlerName", AgentConstants.ORCHESTRATOR_HANDLER_NAME)
            .put("input", Json.write(new OrchestratorInput("go", "session")));
    var result = registry.execute(dispatch);
    var output = Json.parse(result.path("result").asText());
    assertEquals("plan", output.path("llmOperation").asText());
    assertEquals(7, output.path("llmUsage").path("inputTokens").asInt());
    assertEquals(1, output.path("sessionUsage").path("totalCalls").asInt());
  }

  @Test
  void memoryRecallReturnsCopiesAndLiteralSpaceScoring() {
    var store = new InMemoryMemoryStore();
    var old =
        new MemoryEntry(
            "id1", "s", "fact", "hello world", Instant.parse("2020-01-01T00:00:00Z"), 0);
    var recent =
        new MemoryEntry("id2", "s", "fact", "different", Instant.parse("2021-01-01T00:00:00Z"), 0);
    store.store(old);
    store.store(recent);
    assertEquals("id1", store.recall("s", "hello", 1).get(0).id());
    assertEquals("id2", store.recall("s", "hello\tworld", 1).get(0).id());
    assertEquals(0, old.relevanceScore());
    assertThrows(IllegalArgumentException.class, () -> store.recall("s", "x", -1));
  }

  @Test
  void metricsObserverExposesAllInstrumentsAndCollectorSink() {
    var measurements = new ArrayList<String>();
    var m = new MetricsLifecycleObserver((n, k, v, t) -> measurements.add(n));
    m.onEvent("tool_executed", Map.of("toolName", "get", "isSuccess", true, "isMutating", false));
    m.onEvent("session_completed", Map.of("toolCallCount", 1, "estimatedCostUsd", 0.01));
    m.onEvent("approval_requested", Map.of());
    m.onEvent("budget_exceeded", Map.of());
    assertEquals(6, m.snapshot().size());
    assertEquals(6, measurements.size());
    assertTrue(
        m.snapshot().stream()
            .anyMatch(v -> v.instrument().equals("pipelogiq.agent.tool_calls") && v.sum() == 1));
  }

  @Test
  void notificationLegacyRoutesAndDuplicateProtection() throws Exception {
    var sent = new AtomicInteger();
    var router =
        new NotificationRouter()
            .register(
                "telegram",
                (target, n, c) -> {
                  assertEquals("42", target.address());
                  sent.incrementAndGet();
                });
    for (String session : List.of("tg:42", "telegram:42", "42"))
      router.send(
          context().put(AgentConstants.SESSION_ID, session),
          new Notification("response", "hi", null, 1L, Map.of()));
    assertEquals(3, sent.get());
    assertThrows(IllegalArgumentException.class, () -> router.register("tg", (t, n, c) -> {}));
  }
}
