package io.pipelogiq.sdk.testing;

import static org.junit.jupiter.api.Assertions.*;

import io.pipelogiq.sdk.agent.Planner;
import io.pipelogiq.sdk.agent.model.*;
import java.util.*;
import org.junit.jupiter.api.Test;

class MockLlmPlannerTest {
  @Test
  void forksAreIndependentAndScriptsSurviveReuse() {
    var original = new MockLlmPlanner().enqueue(Decision.done("answer"));
    var one = original.fork();
    var two = original.fork();
    assertEquals("answer", one.think(new Planner.Request("hello")).finalAnswer());
    one.assertExhausted();
    assertEquals("answer", two.think(new Planner.Request("hello")).finalAnswer());
    assertEquals(1, original.remainingSteps());
    assertEquals("think", one.invocations().get(0).operation());
  }

  @Test
  void strictScriptsCannotSilentlyFinishAndUnusedStepsAreDetected() {
    var script = new MockLlmPlanner().strict(true);
    assertThrows(IllegalStateException.class, () -> script.think(new Planner.Request("hello")));
    script.enqueue(Decision.done("unused"));
    assertThrows(AssertionError.class, script::assertExhausted);
  }

  @Test
  void scenarioProvidesPlanConfirmationAndSynthesis() {
    var script = new MockLlmPlanner();
    var call = new ToolCall("reserve", Map.of("count", 2), "r");
    new AgentTestScenario(script)
        .withPlan(call)
        .thenRequestConfirmation(call)
        .thenFinishWith("done")
        .withSynthesizedResponse("summary");
    assertEquals("reserve", script.plan(new Planner.Request("x")).toolCalls().get(0).tool());
    assertEquals("need_confirmation", script.think(new Planner.Request("x")).action());
    assertEquals("done", script.think(new Planner.Request("x")).finalAnswer());
    assertEquals("summary", script.synthesize(new Planner.Request("x")).text());
  }
}
