package io.pipelogiq.sdk.agent;

import io.pipelogiq.sdk.agent.llm.*;
import io.pipelogiq.sdk.agent.tools.*;
import java.math.BigDecimal;
import java.time.Duration;
import java.util.*;

/** Worker-owned configuration. Credentials are never serialized into per-run overrides. */
public final class AgentOptions {
  public boolean useReActMode = false,
      requireConfirmationForMutations = false,
      enablePromptCaching = true,
      progressEnabled = true,
      showStepNumber = true,
      showToolName = true;

  /** Require explicit decision envelopes in Think; native provider tool calls remain supported. */
  public boolean strictThinkProtocol = false;

  /** Total durable format-repair attempts per run. Zero retains the original fail-fast behavior. */
  public int maxResponseFormatRetries = 0;

  /** Previous conversation turns loaded for a new run; excludes the new user message. */
  public int maxSessionHistoryTurns = 24;

  public int maxThinkSteps = 20,
      maxConsecutiveToolFailures = 3,
      maxCriticRejections = 2,
      maxOutputTokens = 4096;
  public Integer maxInputTokensPerRun, ollamaContextWindow, ollamaMaxOutputTokens;
  public BigDecimal maxCostUsdPerRun;
  public String systemPrompt,
      targetApiBaseUrl,
      targetApiBearerToken,
      thinkingMessage = "Thinking…",
      toolCallMessage;
  public List<String> thinkingMessages = new ArrayList<>();
  public Map<String, String> toolCallMessages = new HashMap<>(),
      contextInjectionKeys = new LinkedHashMap<>(),
      targetApiHeaders = new LinkedHashMap<>();
  public Map<String, TargetApi> targetApis = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
  public Duration requestTimeout = Duration.ofMinutes(5), toolTimeout = Duration.ofSeconds(100);
  public Provider provider = Provider.ANTHROPIC;
  public String model = "claude-opus-4-6", apiKey, apiBaseUrl;

  /**
   * Optional OpenAI Chat Completions reasoning_effort. Null/blank preserves provider defaults.
   * Currently documented values: none, minimal, low, medium, high, xhigh, max; support is model-specific.
   */
  public String openaiReasoningEffort;
  public Map<Provider, Connection> providers = new EnumMap<>(Provider.class);
  public Map<Step, Route> routes = new EnumMap<>(Step.class);
  public CriticMode criticMode = CriticMode.OFF;
  public boolean criticFailOpen = true;
  public Route criticRoute = new Route(Provider.OPENAI, null);
  public String criticRubric;
  public Connection criticConnection;

  /**
   * Optional worker-owned prices per million tokens. Unknown models use the documented .NET
   * fallback estimates.
   */
  public Map<String, Price> prices = new HashMap<>();

  @com.fasterxml.jackson.annotation.JsonFormat(
      shape = com.fasterxml.jackson.annotation.JsonFormat.Shape.NUMBER)
  public enum CriticMode {
    OFF,
    FINAL,
    MUTATING,
    EVERY_STEP
  }

  public AgentOptions react() {
    useReActMode = true;
    return this;
  }

  public AgentOptions confirmationRequired() {
    requireConfirmationForMutations = true;
    return this;
  }

  public AgentOptions validate() {
    // Validate syntax without freezing the provider's extensible, model-dependent value set.
    if (openaiReasoningEffort != null && !openaiReasoningEffort.isBlank()
        && !openaiReasoningEffort.trim().matches("[a-z][a-z0-9_-]{0,31}"))
      throw new IllegalArgumentException("openaiReasoningEffort must be a short lowercase identifier");
    if (maxThinkSteps < 1
        || maxSessionHistoryTurns < 1
        || maxConsecutiveToolFailures < 1
        || maxCriticRejections < 0
        || maxResponseFormatRetries < 0
        || maxOutputTokens < 1) throw new IllegalArgumentException("Invalid agent limit");
    if (requestTimeout.isNegative()
        || requestTimeout.isZero()
        || toolTimeout.isNegative()
        || toolTimeout.isZero()) throw new IllegalArgumentException("Timeouts must be positive");
    if (maxInputTokensPerRun != null && maxInputTokensPerRun < 0
        || maxCostUsdPerRun != null && maxCostUsdPerRun.signum() < 0)
      throw new IllegalArgumentException("Budget must not be negative");
    return this;
  }

  public record Price(
      BigDecimal input, BigDecimal output, BigDecimal cacheRead, BigDecimal cacheWrite) {}
}
