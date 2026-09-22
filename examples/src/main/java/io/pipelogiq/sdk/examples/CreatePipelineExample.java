package io.pipelogiq.sdk.examples;

import io.pipelogiq.sdk.Pipelogiq;
import io.pipelogiq.sdk.core.PipelogiqClient;
import io.pipelogiq.sdk.core.client.PipelineResponse;
import io.pipelogiq.sdk.core.client.PipelineStatus;
import java.math.BigDecimal;
import java.time.Duration;

/** Producer CLI. Start OrdersExample or SpringOrdersApplication in another terminal first. */
public final class CreatePipelineExample {
  public static void main(String[] args) {
    if (args.length == 0 || args[0].equals("help")) {
      System.out.println("""
          CreatePipelineExample submit <orderId> <amount>
          CreatePipelineExample get <pipelineId>
          CreatePipelineExample wait <pipelineId> [timeoutSeconds]
          CreatePipelineExample validate-failure <orderId>
          CreatePipelineExample idempotency <orderId>
          Run from examples/ with PIPELOGIQ_API_KEY set and an orders worker running.
          """);
      return;
    }
    validateArguments(args);
    try (var client = Pipelogiq.connect("pipelogiq.yml")) {
      switch (args[0]) {
        case "submit" -> {
          var created = submit(client, args[1], new BigDecimal(args[2]), "demo-order-" + args[1]);
          System.out.println("Pipeline ID: " + created.id());
          System.out.println("Next: CreatePipelineExample wait " + created.id());
        }
        case "get" -> print(client.pipelines().get(Long.parseLong(args[1])));
        case "wait" -> print(client.pipelines().waitForCompletion(Long.parseLong(args[1]),
            Duration.ofSeconds(args.length == 3 ? Long.parseLong(args[2]) : 60)));
        case "validate-failure" -> {
          var created = submit(client, args[1], new BigDecimal("-1.00"), "demo-invalid-" + args[1]);
          var failed = client.pipelines().waitForCompletion(created.id(), Duration.ofSeconds(60));
          print(failed);
          if (failed.status() != PipelineStatus.FAILED)
            throw new IllegalStateException("The validation example must fail");
        }
        case "idempotency" -> {
          String key = "demo-idempotency-" + args[1];
          var first = submit(client, args[1], new BigDecimal("42.50"), key);
          var second = submit(client, args[1], new BigDecimal("42.50"), key);
          System.out.println("First ID: " + first.id());
          System.out.println("Second ID: " + second.id());
          System.out.println("Same pipeline: " + (first.id() == second.id()));
          if (first.id() != second.id()) throw new IllegalStateException("Idempotency was not preserved");
          print(client.pipelines().waitForCompletion(first.id(), Duration.ofSeconds(60)));
        }
        default -> throw new IllegalArgumentException("Unknown command: " + args[0]);
      }
    }
  }

  private static PipelineResponse submit(PipelogiqClient client, String id, BigDecimal amount, String key) {
    return client.pipeline("Process order " + id).idempotencyKey(key)
        .stage(ValidateOrder.class, new Order(id, amount))
        .stage(RecordOrder.class)
        .send();
  }

  private static void print(PipelineResponse pipeline) {
    System.out.println("Pipeline " + pipeline.id() + ": " + pipeline.status());
    System.out.println("Recorded: " + Boolean.TRUE.equals(pipeline.context("recorded", Boolean.class)));
    for (var stage : pipeline.stages()) {
      System.out.println(stage.handlerName() + ": " + stage.status()
          + (stage.lastErrorCode() == null ? "" : " (" + stage.lastErrorCode() + ")"));
    }
  }

  private static void validateArguments(String[] args) {
    boolean valid = switch (args[0]) {
      case "submit" -> args.length == 3;
      case "get", "validate-failure", "idempotency" -> args.length == 2;
      case "wait" -> args.length == 2 || args.length == 3;
      default -> false;
    };
    if (!valid) throw new IllegalArgumentException("Invalid arguments; run CreatePipelineExample help");
  }
}
