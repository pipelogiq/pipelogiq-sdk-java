package io.pipelogiq.sdk.agent;

import io.pipelogiq.sdk.agent.model.OrchestratorInput;
import io.pipelogiq.sdk.core.*;
import io.pipelogiq.sdk.core.api.PipelogiqApiClient;
import io.pipelogiq.sdk.core.builders.*;

/** Agent entrypoint; all subsequent stages are appended by the registered runtime. */
public final class AgentPipeline {
  private AgentPipeline() {}

  public static PipelineBuilder create(OrchestratorInput input, PipelogiqOptions options) {
    return PipelineBuilder.create("ai-agent", options)
        .withAction(
            "agent:orchestrator",
            AgentConstants.ORCHESTRATOR_HANDLER_NAME,
            input,
            new StageOptions().retryInterval(120).maxRetries(30));
  }

  public static PipelineBuilder create(OrchestratorInput input, PipelogiqApiClient api) {
    return PipelineBuilder.create("ai-agent", api)
        .withAction(
            "agent:orchestrator",
            AgentConstants.ORCHESTRATOR_HANDLER_NAME,
            input,
            new StageOptions().retryInterval(120).maxRetries(30));
  }
}
