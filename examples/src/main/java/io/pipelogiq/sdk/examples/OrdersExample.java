package io.pipelogiq.sdk.examples;

import io.pipelogiq.sdk.core.PipelogiqOptions;
import io.pipelogiq.sdk.core.builders.*;
import io.pipelogiq.sdk.core.execution.*;
import io.pipelogiq.sdk.http.HttpPipelineRunner;
import java.math.BigDecimal;
import java.time.Duration;

/** Start a local worker, submit a pipeline and optionally register its cron schedule. */
public final class OrdersExample {
  public record Order(String orderId, BigDecimal amount) {}

  public static final class ValidateOrder implements StageHandler<Order> {
    public StageResult execute(Order order, StageContext context) {
      context.throwIfCancelled();
      if (order.amount().signum() <= 0)
        return StageResult.validationError("Amount must be positive");
      context.put("orderId", order.orderId());
      context.logInfo("Order validated");
      return StageResult.success("Valid");
    }
  }

  public static void main(String[] args) throws Exception {
    var options =
        PipelogiqOptions.builder()
            .apiUrl(System.getenv().getOrDefault("PIPELOGIQ_API_URL", "http://localhost:8081"))
            .apiKey(System.getenv("PIPELOGIQ_API_KEY"))
            .workerName("orders-java")
            .maxConcurrency(4)
            .build();
    try (var worker = new HttpPipelineRunner(options)) {
      worker.register("ValidateOrder", Order.class, ValidateOrder::new);
      worker.registerInstance(
          "OrderRecorded",
          Void.class,
          (unused, context) -> StageResult.success("Recorded " + context.get("orderId")));
      var lifetime = worker.start();
      worker.awaitReady(Duration.ofSeconds(30));
      try (var pipeline =
          PipelineBuilder.create("Process order", options)
              .withIdempotencyKey("order-123")
              .addLabel("service", "orders")
              .addContextItem("source", "example")
              .withAction(
                  "Validate",
                  "ValidateOrder",
                  new Order("123", new BigDecimal("42.50")),
                  new StageOptions().timeout(Duration.ofSeconds(30)))) {
        pipeline.asEvent("Record", "OrderRecorded");
        System.out.println("Pipeline ID: " + pipeline.send().path("id").asLong());
      }
      // Enable explicitly: each tick creates a new ordinary pipeline.
      if (args.length > 0 && args[0].equals("--schedule")) {
        try (var schedule =
            ScheduleBuilder.create("weekday-orders", options)
                .cron("0 9 * * 1-5", "Europe/Tallinn")
                .overlapPolicy("Skip")
                .catchup("One", null)
                .withAction(
                    "Validate", "ValidateOrder", new Order("scheduled", new BigDecimal("10.00")))) {
          schedule.apply();
        }
      }
      Runtime.getRuntime().addShutdownHook(new Thread(worker::close));
      lifetime.join();
    }
  }
}
