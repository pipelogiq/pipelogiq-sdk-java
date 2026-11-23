package io.pipelogiq.sdk.agent;

import io.pipelogiq.sdk.agent.llm.Provider;
import io.pipelogiq.sdk.agent.store.*;
import io.pipelogiq.sdk.agent.tools.*;
import java.util.Objects;
import java.util.function.Consumer;

/** Configures an agent without requiring a dependency-injection framework. */
public final class AgentRuntimeBuilder {
  private final AgentOptions options = new AgentOptions();
  private final ToolRegistry tools = new ToolRegistry();
  private Planner planner;
  private AgentSessionStore sessions;
  private boolean sessionHistoryDisabled;
  private AgentMemoryStore memory;
  private NotificationRouter notifications;
  private ToolPolicy policy;
  private ToolAvailability toolAvailability;
  private Critic critic;
  private LifecycleObserver observer;

  AgentRuntimeBuilder() {}

  public AgentRuntimeBuilder configure(Consumer<AgentOptions> configure) {
    Objects.requireNonNull(configure).accept(options);
    return this;
  }

  public AgentRuntimeBuilder provider(Provider provider, String model, String apiKey) {
    options.provider = Objects.requireNonNull(provider);
    options.model = model;
    options.apiKey = apiKey;
    return this;
  }

  public AgentRuntimeBuilder react() {
    options.react();
    return this;
  }

  public AgentRuntimeBuilder confirmationRequired() {
    options.confirmationRequired();
    return this;
  }

  public AgentRuntimeBuilder planner(Planner value) {
    planner = Objects.requireNonNull(value);
    return this;
  }

  public AgentRuntimeBuilder tool(ToolDefinition definition, NativeTool handler) {
    tools.register(definition, handler);
    return this;
  }

  public AgentRuntimeBuilder tool(ToolDefinition definition) {
    tools.register(definition);
    return this;
  }

  public AgentRuntimeBuilder openApi(String urlOrPath) throws Exception {
    tools.openApi(urlOrPath);
    return this;
  }

  public AgentRuntimeBuilder sessions(AgentSessionStore value) {
    sessions = Objects.requireNonNull(value);
    sessionHistoryDisabled = false;
    return this;
  }

  public AgentRuntimeBuilder withoutSessionHistory() {
    sessionHistoryDisabled = true;
    return this;
  }

  public AgentRuntimeBuilder memory(AgentMemoryStore value) {
    memory = Objects.requireNonNull(value);
    return this;
  }

  public AgentRuntimeBuilder stores(AgentStores value) {
    return sessions(value.sessions()).memory(value.memory());
  }

  public AgentRuntimeBuilder notifications(NotificationRouter value) {
    notifications = Objects.requireNonNull(value);
    return this;
  }

  public AgentRuntimeBuilder policy(ToolPolicy value) {
    policy = Objects.requireNonNull(value);
    return this;
  }

  /** Filters tools using current stage state, independently of parameter-aware execution policy. */
  public AgentRuntimeBuilder toolAvailability(ToolAvailability value) {
    toolAvailability = Objects.requireNonNull(value);
    return this;
  }

  public AgentRuntimeBuilder critic(Critic value) {
    critic = Objects.requireNonNull(value);
    return this;
  }

  public AgentRuntimeBuilder observer(LifecycleObserver value) {
    Objects.requireNonNull(value);
    observer = observer == null ? value : LifecycleObserver.composite(observer, value);
    return this;
  }

  /** Dependencies supplied to the builder remain caller-owned. Configure before worker startup. */
  public AgentRuntime build() {
    var runtime =
        planner == null
            ? new AgentRuntime(options, tools)
            : new AgentRuntime(options, planner, tools);
    if (sessions != null) runtime.sessions(sessions);
    if (sessionHistoryDisabled) runtime.withoutSessionHistory();
    if (memory != null) runtime.memory(memory);
    if (notifications != null) runtime.notifications(notifications);
    if (policy != null) runtime.policy(policy);
    if (toolAvailability != null) runtime.toolAvailability(toolAvailability);
    if (critic != null) runtime.critic(critic);
    if (observer != null) runtime.observer(observer);
    return runtime;
  }
}
