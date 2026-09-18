package io.pipelogiq.sdk.integration;

import static io.pipelogiq.sdk.agent.AgentConstants.*;
import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.JsonNode;
import io.pipelogiq.sdk.agent.*;
import io.pipelogiq.sdk.agent.model.*;
import io.pipelogiq.sdk.agent.store.*;
import io.pipelogiq.sdk.agent.tools.*;
import io.pipelogiq.sdk.core.*;
import io.pipelogiq.sdk.core.api.*;
import io.pipelogiq.sdk.http.HttpPipelineRunner;
import io.pipelogiq.sdk.testing.MockLlmPlanner;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.*;

@EnabledIfEnvironmentVariable(named = "PIPELOGIQ_TEST_API_URL", matches = ".+")
class LiveAgentTest {
  static Object context(JsonNode pipeline, String key) {
    for (JsonNode item : pipeline.path("pipelineContextItems"))
      if (item.path("key").asText().equals(key))
        return Json.read(item.path("value").asText(), Object.class);
    return null;
  }

  static OrchestratorInput input(String session) {
    return new OrchestratorInput(
        "Report vessel status",
        session,
        "java-user",
        new ReplyTarget("lab", "local", Map.of()),
        List.of(),
        null);
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  @Timeout(150)
  void planAndReactUseNativeToolSessionsAndNotifications(boolean react) throws Exception {
    String session = "java-agent-" + UUID.randomUUID();
    var options = LiveCoreTest.options(session);
    var calls = new AtomicInteger();
    var messages = new CopyOnWriteArrayList<Notification>();
    var tool = new ToolDefinition("vessel_status", "Read local vessel status").mutating(false);
    var registry =
        new ToolRegistry()
            .register(
                tool,
                (p, c) -> {
                  calls.incrementAndGet();
                  return NativeTool.Output.success(Map.of("vessel", "Aurora", "status", "ready"));
                });
    var planner =
        new MockLlmPlanner()
            .strict(true)
            .plan(new Plan(List.of(new ToolCall("vessel_status", Map.of()))))
            .synthesizedResponse("Aurora is ready");
    if (react)
      planner
          .enqueue(Decision.call(new ToolCall("vessel_status", Map.of())))
          .enqueue(Decision.done("Aurora is ready"));
    var agentOptions = new AgentOptions();
    agentOptions.useReActMode = react;
    var store = new InMemorySessionStore();
    var runtime =
        new AgentRuntime(agentOptions, planner, registry)
            .sessions(store)
            .notifications(
                new NotificationRouter()
                    .register("lab", (target, notification, ctx) -> messages.add(notification)));
    try (var api = new PipelogiqApiClient(options);
        var runner = new HttpPipelineRunner(options)) {
      runtime.registerHandlers(runner.registry());
      var running = runner.start();
      runner.awaitReady(Duration.ofSeconds(30));
      try (var pipeline =
          AgentPipeline.create(input(session), api).addLabel("suite", "java-agent-lab")) {
        JsonNode completed =
            LiveCoreTest.waitPipeline(api, pipeline.send().path("id").asLong(), running);
        assertEquals("Completed", completed.path("status").asText(), completed.toString());
        assertEquals(1, calls.get());
        assertEquals("Aurora is ready", context(completed, FINAL_RESPONSE));
        assertTrue(messages.stream().anyMatch(n -> n.type().equals("response")));
        assertNotNull(store.load(session));
        assertTrue(
            store.load(session).stream().anyMatch(t -> t.type().equals("assistant_response")));
        planner.assertExhausted();
      }
    }
  }

  @ParameterizedTest
  @CsvSource({"false,true", "false,false", "true,true", "true,false"})
  @Timeout(150)
  void actualServerApprovalCannotExecuteRejectedMutation(boolean react, boolean approved)
      throws Exception {
    String session = "java-approval-" + UUID.randomUUID();
    var options = LiveCoreTest.options(session);
    var mutations = new AtomicInteger();
    var notifications = new CopyOnWriteArrayList<Notification>();
    var call = new ToolCall("update_vessel", Map.of("status", "approved"));
    var planner =
        new MockLlmPlanner()
            .strict(true)
            .plan(new Plan(List.of(call)))
            .synthesizedResponse("Change processed");
    if (react) planner.enqueue(Decision.call(call));
    var tools =
        new ToolRegistry()
            .register(
                new ToolDefinition("update_vessel", "Change local fixture state").mutating(true),
                (params, ctx) -> {
                  mutations.incrementAndGet();
                  return NativeTool.Output.success("saved");
                });
    var agentOptions = new AgentOptions().confirmationRequired();
    agentOptions.useReActMode = react;
    var runtime =
        new AgentRuntime(agentOptions, planner, tools)
            .notifications(
                new NotificationRouter().register("lab", (t, n, c) -> notifications.add(n)));
    try (var api = new PipelogiqApiClient(options);
        var runner = new HttpPipelineRunner(options)) {
      runtime.registerHandlers(runner.registry());
      var running = runner.start();
      runner.awaitReady(Duration.ofSeconds(30));
      try (var pipeline = AgentPipeline.create(input(session), api)) {
        long id = pipeline.send().path("id").asLong();
        JsonNode waiting = LiveCoreTest.waitStatus(api, id, "WaitingForApproval");
        assertEquals(0, mutations.get());
        long stageId = 0;
        for (JsonNode stage : waiting.path("stages"))
          if (stage.path("status").asText().equals("WaitingForApproval"))
            stageId = stage.path("id").asLong();
        assertTrue(stageId > 0);
        assertTrue(notifications.stream().anyMatch(n -> n.type().equals("confirmation_required")));
        api.resumeStage(stageId, approved, approved ? null : "Denied by Java Lab");
        JsonNode done = LiveCoreTest.waitPipeline(api, id, running);
        assertTrue(List.of("Completed", "Failed").contains(done.path("status").asText()));
        assertEquals(approved ? 1 : 0, mutations.get());
        if (approved) assertEquals("Completed", done.path("status").asText(), done.toString());
      }
    }
  }

  @Test
  @Timeout(150)
  void criticRevisionAndBudgetTerminalFailure() throws Exception {
    String session = "java-critic-" + UUID.randomUUID();
    var options = LiveCoreTest.options(session);
    var reviews = new AtomicInteger();
    var planner =
        new MockLlmPlanner()
            .strict(true)
            .enqueue(Decision.done("draft"))
            .enqueue(Decision.done("reviewed"));
    var agentOptions = new AgentOptions().react();
    agentOptions.criticMode = AgentOptions.CriticMode.FINAL;
    agentOptions.criticFailOpen = false;
    var runtime =
        new AgentRuntime(agentOptions, planner, new ToolRegistry())
            .critic(
                (request, proposal) ->
                    reviews.getAndIncrement() == 0
                        ? CriticVerdict.reject("revise")
                        : CriticVerdict.approve());
    try (var api = new PipelogiqApiClient(options);
        var runner = new HttpPipelineRunner(options)) {
      runtime.registerHandlers(runner.registry());
      var running = runner.start();
      runner.awaitReady(Duration.ofSeconds(30));
      try (var pipeline = AgentPipeline.create(new OrchestratorInput("Review", session), api)) {
        var done = LiveCoreTest.waitPipeline(api, pipeline.send().path("id").asLong(), running);
        assertEquals("Completed", done.path("status").asText(), done.toString());
        assertEquals("reviewed", context(done, FINAL_RESPONSE));
        assertEquals(2, reviews.get());
        assertTrue(
            planner.invocations().stream()
                .anyMatch(
                    i ->
                        i.request().history().stream()
                            .anyMatch(t -> t.type().equals("critic_feedback"))));
      }
    }
    var budgetOptions = new AgentOptions().react();
    budgetOptions.maxInputTokensPerRun = 0;
    var noCalls = new MockLlmPlanner().strict(true);
    var budgetRuntime = new AgentRuntime(budgetOptions, noCalls, new ToolRegistry());
    try (var api = new PipelogiqApiClient(options);
        var runner = new HttpPipelineRunner(LiveCoreTest.options(session + "-budget"))) {
      budgetRuntime.registerHandlers(runner.registry());
      var running = runner.start();
      runner.awaitReady(Duration.ofSeconds(30));
      try (var pipeline = AgentPipeline.create(new OrchestratorInput("Budget", session), api)) {
        var done = LiveCoreTest.waitPipeline(api, pipeline.send().path("id").asLong(), running);
        assertEquals("Failed", done.path("status").asText(), done.toString());
        assertEquals("BUDGET_EXCEEDED", context(done, TERMINAL_FAILURE_CODE));
        assertTrue(noCalls.invocations().isEmpty());
      }
    }
  }
}
