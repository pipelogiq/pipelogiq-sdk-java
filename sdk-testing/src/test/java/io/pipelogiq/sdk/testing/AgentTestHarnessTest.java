package io.pipelogiq.sdk.testing;

import static org.junit.jupiter.api.Assertions.*;

import io.pipelogiq.sdk.agent.*;
import io.pipelogiq.sdk.agent.model.*;
import io.pipelogiq.sdk.agent.store.*;
import io.pipelogiq.sdk.agent.tools.*;
import java.util.*;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class AgentTestHarnessTest {
  @Test
  void defaultSessionStoreAndHistoryPolicyApplyAcrossRepeatedRuns() {
    var histories = new ArrayList<List<ConversationTurn>>();
    var planner =
        new Planner() {
          public Plan plan(Request request) {
            throw new AssertionError("ReAct expected");
          }

          public TextResult synthesize(Request request) {
            return new TextResult("done");
          }

          public Decision think(Request request) {
            histories.add(List.copyOf(request.history()));
            return Decision.done("answer to " + request.message());
          }
        };
    var harness =
        AgentTestHarness.create(options -> options.maxSessionHistoryTurns = 3).withPlanner(planner);
    for (int run = 0; run < 10; run++)
      assertTrue(harness.run("message-" + run, "shared").isSuccess());
    assertEquals(List.of("message-0"), histories.get(0).stream().map(ConversationTurn::content).toList());
    assertEquals("message-1", histories.get(1).get(histories.get(1).size() - 1).content());
    assertEquals(4, histories.get(9).size());
    assertTrue(histories.get(9).stream().noneMatch(turn -> "message-0".equals(turn.content())));
  }

  private static ToolDefinition lookup() {
    return new ToolDefinition("lookup", "Read a value").mutating(false);
  }

  private static ToolDefinition reserve() {
    return new ToolDefinition("reserve", "Reserve inventory").mutating(true);
  }

  private static ToolCall reservation() {
    return new ToolCall("reserve", Map.of("quantity", 2), "reservation");
  }

  private static AgentTestHarness plan() {
    return AgentTestHarness.create(
            o -> {
              o.useReActMode = false;
              o.requireConfirmationForMutations = true;
            })
        .withNativeTool(
            reserve(), (p, c) -> NativeTool.Output.success(Map.of("reserved", p.get("quantity"))))
        .withScenario(s -> s.withPlan(reservation()).withSynthesizedResponse("reserved"));
  }

  @Test
  void realHandlersExecuteNativeToolAndRepeatFreshScript() {
    var harness =
        AgentTestHarness.create()
            .withNativeTool(lookup(), (p, c) -> NativeTool.Output.success(Map.of("answer", 42)))
            .withScenario(s -> s.thenCallTool("lookup").thenFinishWith("found"));
    for (int run = 0; run < 2; run++) {
      var result = harness.run("look up", "session-" + run);
      assertTrue(result.isSuccess(), result.errorMessage());
      assertEquals(List.of("lookup"), result.toolCallsExecuted());
      assertEquals("found", result.finalResponse());
      assertTrue(
          result.stageResults().stream()
              .anyMatch(s -> s.handlerName().equals(AgentConstants.TOOL_HANDLER_NAME)));
      assertTrue(
          result.stageResults().stream()
              .anyMatch(s -> s.handlerName().equals(AgentConstants.RESPONDER_HANDLER_NAME)));
    }
  }

  @Test
  void approvalWithoutExplicitDecisionPausesBeforeMutation() {
    var result = plan().run("reserve");
    assertFalse(result.isSuccess());
    assertTrue(result.isWaitingForApproval());
    assertTrue(result.toolCallsExecuted().isEmpty());
    assertTrue(result.stageResults().stream().anyMatch(AgentTestStageResult::isWaitingForApproval));
  }

  @Test
  void explicitApprovalExecutesMutationExactlyOnce() {
    var result = plan().withApprovalDecision(true).run("reserve");
    assertTrue(result.isSuccess(), result.errorMessage());
    assertFalse(result.isWaitingForApproval());
    assertEquals(List.of("reserve"), result.toolCallsExecuted());
  }

  @Test
  void explicitRejectionSkipsMutationAndReachesResponder() {
    var result = plan().withApprovalDecision(false, "User cancelled").run("reserve");
    assertTrue(result.isSuccess(), result.errorMessage());
    assertTrue(result.toolCallsExecuted().isEmpty());
    assertEquals(
        "User cancelled", result.getContextValue(AgentConstants.REJECTION_REASON, String.class));
  }

  @Test
  void actualContextPatchesPreserveTypedValuesAndRemoveKeys() {
    var result =
        AgentTestHarness.create()
            .withNativeTool(
                lookup(),
                (p, c) -> {
                  c.remove("obsolete");
                  c.putSensitive("secret", Map.of("count", 7));
                  return NativeTool.Output.success("ok");
                })
            .withScenario(s -> s.thenCallTool("lookup").thenFinishWith("done"))
            .run("work", "s", Map.of("obsolete", "remove me", "keep", List.of(1, 2)));
    assertTrue(result.isSuccess(), result.errorMessage());
    assertFalse(result.contextSnapshot().containsKey("obsolete"));
    assertEquals(List.of(1, 2), result.getContextValue("KEEP", List.class));
    assertEquals(Map.of("count", 7), result.getContextValue("secret", Map.class));
  }

  @Test
  void deniedToolNeverInvokesFixture() {
    var count = new AtomicInteger();
    var result =
        AgentTestHarness.create()
            .withNativeTool(
                lookup(),
                (p, c) -> {
                  count.incrementAndGet();
                  return NativeTool.Output.success("unexpected");
                })
            .withToolPolicy((tool, parameters, context) -> false)
            .withScenario(s -> s.thenCallTool("lookup").thenFinishWith("denied gracefully"))
            .run("read");
    assertEquals(0, count.get());
    assertTrue(result.toolCallsExecuted().isEmpty());
    assertTrue(result.isSuccess(), result.errorMessage());
  }

  @Test
  void sessionStoreRetainsConversationAcrossRuns() {
    var sessions = new InMemorySessionStore();
    var harness =
        AgentTestHarness.create()
            .withSessionStore(sessions)
            .withScenario(s -> s.thenFinishWith("saved"));
    assertTrue(harness.run("remember this", "shared").isSuccess());
    assertNotNull(sessions.load("shared"));
    assertTrue(
        sessions.load("shared").stream()
            .anyMatch(t -> t.content() != null && t.content().contains("remember this")));
    assertTrue(harness.run("next", "shared").isSuccess());
  }

  @Test
  void providerFailureCannotLookLikeSuccessfulCompletion() {
    var planner =
        new Planner() {
          public Plan plan(Request r) {
            throw new IllegalStateException("provider offline");
          }

          public Decision think(Request r) {
            throw new IllegalStateException("provider offline");
          }

          public TextResult synthesize(Request r) {
            throw new IllegalStateException("provider offline");
          }
        };
    var result = AgentTestHarness.create().withPlanner(planner).run("work");
    assertFalse(result.isSuccess());
    assertNotNull(result.errorCode());
  }

  @Test
  void finalNotificationFailureRetainsMachineReadableFallback() {
    var router =
        new NotificationRouter()
            .register(
                "test",
                (target, n, c) -> {
                  throw new IllegalStateException("delivery failed");
                });
    var result =
        AgentTestHarness.create()
            .withNotificationRouter(router)
            .withScenario(s -> s.thenFinishWith("done"))
            .run("hello");
    assertTrue(result.isSuccess(), result.errorMessage());
    assertEquals("done", result.finalResponse());
    assertNotNull(result.getContextValue(AgentConstants.PENDING_NOTIFICATION, Notification.class));
  }

  @Test
  void failedConfirmationDeliveryDoesNotAuthorizeMutation() {
    var router =
        new NotificationRouter()
            .register(
                "test",
                (target, n, c) -> {
                  throw new IllegalStateException("delivery failed");
                });
    var result = plan().withNotificationRouter(router).withApprovalDecision(true).run("reserve");
    assertFalse(result.isSuccess());
    assertTrue(result.toolCallsExecuted().isEmpty());
    assertNotNull(result.errorCode());
  }

  @Test
  void callerCancellationIsRethrown() {
    Thread.currentThread().interrupt();
    try {
      assertThrows(CancellationException.class, () -> AgentTestHarness.create().run("stop"));
    } finally {
      Thread.interrupted();
    }
  }

  @Test
  void lastThinkCrossingBudgetCannotFinishSuccessfully() {
    var usage = new Usage("OpenAI", "fixture", 2, 1, 0, 0, java.math.BigDecimal.ZERO);
    var planner =
        new MockLlmPlanner()
            .enqueue(
                new Decision("done", null, List.of(), null, "Should not be success", null, usage));
    var warnings = new ArrayList<Map<String, Object>>();
    var result =
        AgentTestHarness.create(o -> o.maxInputTokensPerRun = 1)
            .withPlanner(planner)
            .withLifecycleObserver(
                (event, data) -> {
                  if (event.equals("budget_exceeded")) warnings.add(data);
                })
            .run("work");
    assertFalse(result.isSuccess());
    assertEquals("BUDGET_EXCEEDED", result.errorCode());
    assertEquals(true, result.getContextValue(AgentConstants.TERMINAL_FAILURE, Boolean.class));
    assertEquals(1, warnings.size());
  }

  @Test
  void criticFailClosedCannotExecuteRejectedMutation() {
    var result =
        AgentTestHarness.create(
                o -> {
                  o.criticMode = AgentOptions.CriticMode.MUTATING;
                  o.criticFailOpen = false;
                  o.maxCriticRejections = 0;
                })
            .withNativeTool(reserve(), (p, c) -> NativeTool.Output.success("must not execute"))
            .withScenario(s -> s.thenCallTool("reserve", Map.of("quantity", 2)))
            .withCritic(
                (request, proposal) ->
                    new CriticVerdict(
                        false, "Unsafe proposal", List.of("constraint"), 0.9, null, null))
            .run("reserve");
    assertFalse(result.isSuccess());
    assertEquals("CRITIC_REJECTED", result.errorCode());
    assertTrue(result.toolCallsExecuted().isEmpty());
  }

  @Test
  void observerFailuresDoNotChangeProductionFlow() {
    var result =
        AgentTestHarness.create()
            .withLifecycleObserver(
                (event, data) -> {
                  throw new IllegalStateException("observer unavailable");
                })
            .withScenario(s -> s.thenFinishWith("done"))
            .run("hello");
    assertTrue(result.isSuccess(), result.errorMessage());
    assertEquals("done", result.finalResponse());
  }
}
