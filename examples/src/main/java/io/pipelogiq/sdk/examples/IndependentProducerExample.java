package io.pipelogiq.sdk.examples;

import io.pipelogiq.sdk.Pipelogiq;
import io.pipelogiq.sdk.core.client.StageRef;
import java.math.BigDecimal;
import java.time.Duration;

/** A producer knows wire contracts, without importing any worker implementation classes. */
public final class IndependentProducerExample {
  public record OrderCommand(String orderId, BigDecimal amount) {}

  private static final StageRef<OrderCommand> VALIDATE =
      StageRef.of("ValidateOrder", OrderCommand.class);
  private static final StageRef<Void> RECORD = StageRef.noInput("RecordOrder");

  public static void main(String[] args) {
    if (args.length == 0 || args[0].equals("help")) {
      System.out.println("IndependentProducerExample <orderId> <amount>");
      return;
    }
    if (args.length != 2) throw new IllegalArgumentException("Expected <orderId> <amount>");
    try (var client = Pipelogiq.connect("pipelogiq.yml")) {
      var created = client.pipeline("Independent producer " + args[0])
          .idempotencyKey("independent-order-" + args[0])
          .stage(VALIDATE, new OrderCommand(args[0], new BigDecimal(args[1])))
          .stage(RECORD)
          .send();
      var completed = client.pipelines().waitForCompletion(created.id(), Duration.ofSeconds(60));
      System.out.println("Pipeline " + completed.id() + ": " + completed.status());
      System.out.println("Recorded: " + completed.context("recorded", Boolean.class));
    }
  }
}
