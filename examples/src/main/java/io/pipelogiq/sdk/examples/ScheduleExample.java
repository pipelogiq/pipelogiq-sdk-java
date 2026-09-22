package io.pipelogiq.sdk.examples;

import io.pipelogiq.sdk.Pipelogiq;
import io.pipelogiq.sdk.core.PipelogiqClient;
import io.pipelogiq.sdk.core.ScheduleDraft;
import io.pipelogiq.sdk.core.client.CatchupPolicy;
import io.pipelogiq.sdk.core.client.OverlapPolicy;
import io.pipelogiq.sdk.core.client.ScheduleResponse;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;

/** Explicit schedule management; recurring schedules continue until paused or archived. */
public final class ScheduleExample {
  public static void main(String[] args) {
    if (args.length == 0 || args[0].equals("help")) {
      System.out.println("""
          ScheduleExample cron <name> "<five-field expression>" [timeZone]
          ScheduleExample interval <name> <seconds: minimum 10>
          ScheduleExample once <name> <delaySeconds>
          ScheduleExample get|pause|resume|trigger|history|archive <name>
          ScheduleExample list
          """);
      return;
    }
    validateArguments(args);
    try (var client = Pipelogiq.connect("pipelogiq.yml")) {
      switch (args[0]) {
        case "cron" -> print(template(client, args[1])
            .cron(args[2], args.length == 4 ? args[3] : "UTC").apply());
        case "interval" -> print(template(client, args[1])
            .every(Duration.ofSeconds(Long.parseLong(args[2]))).apply());
        case "once" -> {
          long delay = Long.parseLong(args[2]);
          if (delay < 1) throw new IllegalArgumentException("delaySeconds must be positive");
          print(template(client, args[1]).runOnceAt(Instant.now().plusSeconds(delay)).apply());
        }
        case "get" -> print(client.schedules().get(args[1]));
        case "pause" -> print(client.schedules().pause(args[1]));
        case "resume" -> print(client.schedules().resume(args[1]));
        case "archive" -> print(client.schedules().archive(args[1]));
        case "trigger" -> {
          long pipelineId = client.schedules().trigger(args[1]).pipelineId();
          System.out.println("Triggered pipeline ID: " + pipelineId);
          System.out.println("Next: CreatePipelineExample wait " + pipelineId);
        }
        case "history" -> {
          var history = client.schedules().history(args[1]);
          System.out.println("Runs on this page: " + history.runs().size());
          for (var run : history.runs())
            System.out.println("Run " + run.id() + ": " + run.trigger() + ", " + run.outcome()
                + ", pipeline=" + run.pipelineId() + ", status=" + run.pipelineStatus());
          if (history.hasNext()) System.out.println("More runs available; next cursor: " + history.nextCursor());
        }
        case "list" -> {
          var page = client.schedules().list();
          page.schedules().forEach(ScheduleExample::print);
          if (page.hasNext()) System.out.println("More schedules available; next cursor: " + page.nextCursor());
        }
        default -> throw new IllegalArgumentException("Unknown command: " + args[0]);
      }
    }
  }

  private static ScheduleDraft template(PipelogiqClient client, String name) {
    return client.schedule(name).overlapPolicy(OverlapPolicy.SKIP).catchup(CatchupPolicy.ONE)
        .label("example", "orders-schedule")
        .stage(ValidateOrder.class, new Order("scheduled-" + name, new BigDecimal("10.00")))
        .stage(RecordOrder.class);
  }

  private static void print(ScheduleResponse schedule) {
    System.out.println("Schedule " + schedule.name() + ": " + schedule.status()
        + ", kind=" + schedule.kind() + ", next=" + schedule.nextRunAt());
  }

  private static void validateArguments(String[] args) {
    boolean valid = switch (args[0]) {
      case "cron" -> args.length == 3 || args.length == 4;
      case "interval", "once" -> args.length == 3;
      case "get", "pause", "resume", "trigger", "history", "archive" -> args.length == 2;
      case "list" -> args.length == 1;
      default -> false;
    };
    if (!valid) throw new IllegalArgumentException("Invalid arguments; run ScheduleExample help");
  }
}
