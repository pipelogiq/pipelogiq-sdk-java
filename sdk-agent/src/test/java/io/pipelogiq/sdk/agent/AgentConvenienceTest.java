package io.pipelogiq.sdk.agent;

import static org.junit.jupiter.api.Assertions.*;

import io.pipelogiq.sdk.agent.model.*;
import io.pipelogiq.sdk.agent.store.*;
import io.pipelogiq.sdk.agent.tools.*;
import io.pipelogiq.sdk.core.Json;
import io.pipelogiq.sdk.core.execution.*;
import java.util.*;
import org.junit.jupiter.api.Test;

class AgentConvenienceTest {
  private static StageContext context(String message, String session) {
    return new StageContext(Json.object().put("pipelineId", 1).put("stageId", 10))
        .put(AgentConstants.ORIGINAL_MESSAGE, message)
        .put(AgentConstants.SESSION_ID, session);
  }

  private static final class RecordingPlanner implements Planner {
    final List<Request> requests = new ArrayList<>();

    public Plan plan(Request request) {
      requests.add(request);
      return Plan.answer("done");
    }

    public Decision think(Request request) {
      requests.add(request);
      return Decision.done("done");
    }

    public TextResult synthesize(Request request) {
      requests.add(request);
      return new TextResult("done");
    }
  }

  @Test
  void defaultRuntimePreservesSessionsAcrossRunsAndIsolatesSessionIds() throws Exception {
    var planner = new RecordingPlanner();
    var runtime = new AgentRuntime(new AgentOptions().react(), planner, new ToolRegistry());
    runtime.respond(context("My name is Jane", "one").put("agent:directAnswer", "Hello Jane"));
    runtime.think(context("What is my name?", "one"));
    assertEquals(
        List.of("My name is Jane", "Hello Jane", "What is my name?"),
        planner.requests.get(0).history().stream().map(ConversationTurn::content).toList());
    runtime.think(context("Who am I?", "two"));
    assertEquals(List.of("Who am I?"), planner.requests.get(1).history().stream().map(ConversationTurn::content).toList());
    runtime.sessions().clear("one");
    runtime.think(context("Who am I now?", "one"));
    assertEquals(List.of("Who am I now?"), planner.requests.get(2).history().stream().map(ConversationTurn::content).toList());
  }

  @Test
  void priorHistoryIsBoundedBeforeProviderAndRetainsNewestTurns() throws Exception {
    for (int limit : List.of(24, 3)) {
      var options = new AgentOptions().react();
      options.maxSessionHistoryTurns = limit;
      var planner = new RecordingPlanner();
      var runtime = new AgentRuntime(options, planner, new ToolRegistry());
      var history = new ArrayList<ConversationTurn>();
      for (int i = 0; i < 40; i++)
        history.add(new ConversationTurn("user_message", null, "turn-" + i, null));
      runtime.sessions().save("one", history);
      runtime.think(context("new message", "one"));
      var supplied = planner.requests.get(0).history();
      assertEquals(limit + 1, supplied.size());
      assertEquals("turn-" + (40 - limit), supplied.get(0).content());
      assertEquals("new message", supplied.get(limit).content());
      assertEquals(
          40,
          runtime.sessions().load("one").size(),
          "Reading must not mutate the persisted history");
    }
  }

  @Test
  void builderSuppliesTypedToolsMemoryAndMultipleObservers() throws Exception {
    var planner = new RecordingPlanner();
    var observed = new ArrayList<String>();
    var typed =
        new TypedLifecycleObserver() {
          public void onToolExecuted(AgentLifecycleEvents.ToolExecuted event) {
            assertEquals("status", event.toolName());
            assertTrue(event.isSuccess());
            assertNotNull(event.occurredAt());
            observed.add("typed");
          }
        };
    var runtime =
        AgentRuntime.builder()
            .react()
            .planner(planner)
            .tool(
                new ToolDefinition("status", "Read status").mutating(false),
                (parameters, context) -> NativeTool.Output.success("ready"))
            .observer((name, details) -> observed.add(name))
            .observer(typed)
            .build();
    runtime.memory().store(new MemoryEntry("one", "preference", "prefers metric units"));
    runtime.think(context("metric", "one"));
    assertTrue(planner.requests.get(0).systemPrompt().contains("prefers metric units"));
    runtime.tool(Json.object().put("toolName", "status"), context("go", "one"));
    assertEquals(List.of("tool_executed", "typed"), observed);
  }

  @Test
  void bulkRegistrationDoesNotPartiallyApplyDuplicates() {
    var registry = new ToolRegistry().register(new ToolDefinition("existing", "existing"));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            registry.registerAll(
                List.of(
                    new ToolDefinition("new", "new"),
                    new ToolDefinition("EXISTING", "duplicate"))));
    assertNull(registry.find("new"));
    assertEquals(1, registry.all().size());
  }

  @Test
  void invalidHistoryLimitIsRejectedBeforeRuntimeStarts() {
    var options = new AgentOptions();
    options.maxSessionHistoryTurns = 0;
    assertThrows(
        IllegalArgumentException.class,
        () -> new AgentRuntime(options, new RecordingPlanner(), new ToolRegistry()));
  }
}
