package io.pipelogiq.sdk.examples;

import io.pipelogiq.sdk.Pipelogiq;
import io.pipelogiq.sdk.core.builders.StageOptions;
import io.pipelogiq.sdk.core.client.Backoff;
import io.pipelogiq.sdk.core.client.StageDefinition;
import io.pipelogiq.sdk.core.execution.*;
import java.math.BigDecimal;
import java.time.Duration;

/** Server retries, context and a dynamically appended stage, with separate worker/producer modes. */
public final class WorkflowExample {
  public static void main(String[] args) {
    if (args.length == 0 || args[0].equals("help")) {
      System.out.println("WorkflowExample worker\nWorkflowExample submit <orderId>");
      return;
    }
    if (args[0].equals("worker") && args.length == 1) {
      Pipelogiq.worker().config("pipelogiq.yml")
          .stages(ValidateOrder.class, FetchInventory.class, RecordOrder.class, AppendAudit.class, AuditOrder.class)
          .run();
      return;
    }
    if (!args[0].equals("submit") || args.length != 2)
      throw new IllegalArgumentException("Use worker or submit <orderId>");
    try (var client = Pipelogiq.connect("pipelogiq.yml")) {
      var retry = new StageOptions().maxRetries(2).retryInterval(Duration.ofSeconds(1))
          .backoff(Backoff.EXPONENTIAL).maxRetryInterval(Duration.ofSeconds(5))
          .retryOnErrorCodes("UPSTREAM_ERROR").timeout(Duration.ofSeconds(15));
      var created = client.pipeline("Inventory and audit " + args[1])
          .idempotencyKey("workflow-order-" + args[1])
          .label("example", "retry-and-append").context("source", "cookbook")
          .stage(ValidateOrder.class, new Order(args[1], new BigDecimal("42.50")))
          .stage(FetchInventory.class, retry)
          .stage(RecordOrder.class)
          .stage(AppendAudit.class)
          .send();
      var completed = client.pipelines().waitForCompletion(created.id(), Duration.ofSeconds(90));
      System.out.println("Pipeline " + completed.id() + ": " + completed.status());
      System.out.println("Inventory available: " + completed.context("inventoryAvailable", Boolean.class));
      System.out.println("Audit appended: " + completed.context("audited", Boolean.class));
      System.out.println("Stages: " + completed.stages().size());
    }
  }

  @Stage("ExampleFetchInventory")
  public static final class FetchInventory implements NoInputStageHandler {
    public StageResult execute(StageContext context) {
      context.require("validatedOrder", Order.class);
      if (context.attempt() == 1) {
        context.logWarning("Simulated temporary inventory outage; the server will retry");
        return StageResult.upstreamError("Inventory temporarily unavailable");
      }
      context.put("inventoryAvailable", true);
      return StageResult.success("Inventory recovered on attempt " + context.attempt());
    }
  }

  @Stage("ExampleAppendAudit")
  public static final class AppendAudit implements NoInputStageHandler {
    public StageResult execute(StageContext context) {
      context.require("validatedOrder", Order.class);
      // Return the new stage with this result, so the server applies it at the stage boundary.
      return StageResult.success("Append audit").append(StageDefinition.of(AuditOrder.class).toJson());
    }
  }

  @Stage("ExampleAuditOrder")
  public static final class AuditOrder implements NoInputStageHandler {
    public StageResult execute(StageContext context) {
      Order order = context.require("validatedOrder", Order.class);
      context.put("audited", true);
      context.logInfo("Demo audit for " + order.orderId());
      return StageResult.success();
    }
  }
}
