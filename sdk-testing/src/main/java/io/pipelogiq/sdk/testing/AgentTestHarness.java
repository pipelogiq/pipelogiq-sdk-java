package io.pipelogiq.sdk.testing;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.pipelogiq.sdk.agent.*;
import io.pipelogiq.sdk.agent.model.*;
import io.pipelogiq.sdk.agent.store.*;
import io.pipelogiq.sdk.agent.tools.*;
import io.pipelogiq.sdk.core.Json;
import io.pipelogiq.sdk.core.execution.*;
import java.util.*;
import java.util.concurrent.CancellationException;
import java.util.function.Consumer;

/**
 * Executes production agent handlers through HandlerRegistry with serialized inputs, appended
 * stages, and context patches. Confirmation requires explicit decisions. This sequential in-process
 * scheduler does not simulate server retries, concurrency, transports, or durable persistence.
 * Register native fixtures; this harness does not expose HTTP tool registration. A harness instance
 * is reusable, but callers should not run the same instance concurrently.
 */
public final class AgentTestHarness {
  private final AgentOptions options;
  private final MockLlmPlanner script = new MockLlmPlanner();
  private final List<ToolFixture> tools = new ArrayList<>();
  private final List<Approval> approvals = new ArrayList<>();
  private Planner planner;
  private ToolPolicy policy;
  private Critic critic;
  private LifecycleObserver observer;
  private AgentSessionStore sessions = new InMemorySessionStore();
  private AgentMemoryStore memory = new InMemoryMemoryStore();
  private NotificationRouter notifications;

  private record ToolFixture(ToolDefinition definition, NativeTool handler) {}

  private record Approval(boolean approved, String reason) {}

  private AgentTestHarness(AgentOptions options) {
    this.options = options;
  }

  public static AgentTestHarness create() {
    return create(o -> {});
  }

  public static AgentTestHarness create(Consumer<AgentOptions> configure) {
    var options = new AgentOptions().react();
    configure.accept(options);
    return new AgentTestHarness(options.validate());
  }

  public AgentTestHarness withNativeTool(ToolDefinition definition, NativeTool handler) {
    tools.add(new ToolFixture(Objects.requireNonNull(definition), Objects.requireNonNull(handler)));
    return this;
  }

  public AgentTestHarness withScenario(Consumer<AgentTestScenario> configure) {
    configure.accept(new AgentTestScenario(script));
    return this;
  }

  public AgentTestHarness withPlanner(Planner value) {
    planner = Objects.requireNonNull(value);
    return this;
  }

  public AgentTestHarness withToolPolicy(ToolPolicy value) {
    policy = Objects.requireNonNull(value);
    return this;
  }

  public AgentTestHarness withCritic(Critic value) {
    critic = Objects.requireNonNull(value);
    return this;
  }

  public AgentTestHarness withLifecycleObserver(LifecycleObserver value) {
    observer = Objects.requireNonNull(value);
    return this;
  }

  public AgentTestHarness withSessionStore(AgentSessionStore value) {
    sessions = Objects.requireNonNull(value);
    return this;
  }

  public AgentTestHarness withMemoryStore(AgentMemoryStore value) {
    memory = Objects.requireNonNull(value);
    return this;
  }

  public AgentTestHarness withNotificationRouter(NotificationRouter value) {
    notifications = Objects.requireNonNull(value);
    return this;
  }

  public AgentTestHarness withApprovalDecision(boolean approved) {
    return withApprovalDecision(approved, null);
  }

  public AgentTestHarness withApprovalDecision(boolean approved, String reason) {
    approvals.add(new Approval(approved, reason));
    return this;
  }

  public AgentTestResult run(String message) {
    return run(message, null, Map.of());
  }

  public AgentTestResult run(String message, String sessionId) {
    return run(message, sessionId, Map.of());
  }

  public AgentTestResult run(String message, String sessionId, Map<String, Object> contextPayload) {
    checkCancelled();
    var calls = new ArrayList<String>();
    var stages = new ArrayList<AgentTestStageResult>();
    var delivered = new ArrayList<Notification>();
    var registry = new HandlerRegistry();
    var toolRegistry = new ToolRegistry();
    for (var fixture : tools)
      toolRegistry.register(
          fixture.definition(),
          (parameters, context) -> {
            calls.add(fixture.definition().name);
            return fixture.handler().execute(parameters, context);
          });
    var router =
        notifications != null
            ? notifications
            : new NotificationRouter()
                .register("test", (target, notification, context) -> delivered.add(notification));
    var runtime =
        new AgentRuntime(options, planner == null ? script.fork() : planner, toolRegistry)
            .sessions(sessions)
            .memory(memory)
            .notifications(router)
            .critic(
                critic != null
                    ? critic
                    : (request, proposal) -> {
                      throw new IllegalStateException("Configure withCritic for critic tests");
                    });
    if (policy != null) runtime.policy(policy);
    if (observer != null) runtime.observer(observer);
    runtime.registerHandlers(registry);
    var items = new TreeMap<String, ObjectNode>(String.CASE_INSENSITIVE_ORDER);
    contextPayload.forEach((key, value) -> items.put(key, StageContext.encode(key, value, false)));
    var queue = new ArrayDeque<ObjectNode>();
    ReplyTarget reply =
        items.containsKey(AgentConstants.REPLY_TARGET)
            ? null
            : new ReplyTarget("test", "harness", Map.of());
    queue.add(
        stage(
            AgentConstants.ORCHESTRATOR_HANDLER_NAME,
            new OrchestratorInput(message, sessionId, null, reply, List.of(), null)));
    var decisions = new ArrayDeque<>(approvals);
    boolean waiting = false, completed = false;
    String errorCode = null, errorMessage = null;
    int id = 0;
    while (!queue.isEmpty()) {
      checkCancelled();
      if (++id > Math.max(100, (long) options.maxThinkSteps * 10)) {
        errorCode = "HARNESS_STAGE_LIMIT";
        errorMessage = "In-process stage limit reached.";
        break;
      }
      ObjectNode stage = queue.removeFirst();
      String handler = stage.path("stageHandlerName").asText();
      try {
        ObjectNode dispatch =
            stage
                .deepCopy()
                .put("pipelineId", 1)
                .put("stageId", id)
                .put("executionId", "harness-" + id)
                .put("attempt", 1);
        dispatch.set("contextItems", Json.value(items.values()));
        ObjectNode outcome = roundtrip(registry.execute(roundtrip(dispatch)));
        for (JsonNode patch : outcome.path("contextItems")) {
          String key = patch.path("key").asText();
          if (patch.path("isDeleted").asBoolean()) items.remove(key);
          else items.put(key, (ObjectNode) patch.deepCopy());
        }
        boolean success = outcome.path("isSuccess").asBoolean();
        boolean approval = outcome.path("isWaitingForApproval").asBoolean();
        stages.add(
            new AgentTestStageResult(handler, success, approval, text(outcome, "errorCode")));
        for (JsonNode append : outcome.path("appendedStages"))
          queue.addLast((ObjectNode) append.deepCopy());
        if (approval) {
          if (decisions.isEmpty()) {
            waiting = true;
            break;
          }
          var decision = decisions.removeFirst();
          items.put(
              AgentConstants.APPROVAL_DECISION,
              StageContext.encode(AgentConstants.APPROVAL_DECISION, decision.approved(), false));
          if (!decision.approved()) {
            String reason =
                decision.reason() == null
                    ? "The action was cancelled by the user."
                    : decision.reason();
            items.put(
                AgentConstants.REJECTION_REASON,
                StageContext.encode(AgentConstants.REJECTION_REASON, reason, false));
            items.put(
                "agent:directAnswer", StageContext.encode("agent:directAnswer", reason, false));
            while (!queue.isEmpty()
                && !Set.of(AgentConstants.THINK_HANDLER_NAME, AgentConstants.RESPONDER_HANDLER_NAME)
                    .contains(queue.peekFirst().path("stageHandlerName").asText()))
              queue.removeFirst();
          }
        }
        if (!success && !approval) {
          if (errorCode == null) {
            errorCode = Optional.ofNullable(text(outcome, "errorCode")).orElse("STAGE_FAILED");
            errorMessage = text(outcome, "result");
          }
          if (queue.isEmpty()
              || !queue.peekFirst().path("options").path("runNextIfFailed").asBoolean()) break;
        }
        if (handler.equals(AgentConstants.RESPONDER_HANDLER_NAME) && success) completed = true;
      } catch (CancellationException e) {
        throw e;
      } catch (Exception e) {
        errorCode = "UNHANDLED_EXCEPTION";
        errorMessage = e.getMessage();
        break;
      }
    }
    ObjectNode snapshotDispatch = Json.object();
    snapshotDispatch.set("contextItems", Json.value(items.values()));
    var snapshot = new StageContext(snapshotDispatch).snapshot();
    Object response = snapshot.get(AgentConstants.FINAL_RESPONSE);
    return new AgentTestResult(
        completed && !waiting && errorCode == null,
        waiting,
        errorCode,
        errorMessage,
        response instanceof String ? (String) response : "",
        calls,
        stages,
        snapshot,
        delivered);
  }

  private static ObjectNode stage(String handler, Object input) {
    var value = Json.object().put("stageHandlerName", handler);
    value.set("input", Json.value(input));
    return value;
  }

  private static ObjectNode roundtrip(ObjectNode value) {
    return Json.read(Json.write(value), ObjectNode.class);
  }

  private static String text(JsonNode node, String key) {
    return node.hasNonNull(key) ? node.path(key).asText() : null;
  }

  private static void checkCancelled() {
    if (Thread.currentThread().isInterrupted())
      throw new CancellationException("Harness interrupted");
  }
}
