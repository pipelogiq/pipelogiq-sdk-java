# Server-managed schedules

Schedules create pipelines on the server. The worker only registers the stage handlers; it does not need an in-process timer, cron library or a permanently running producer. Use the same `PipelogiqClient` and stage contracts as for ordinary pipelines.

On server `v0.5.2` an automatic tick is recorded as `Skipped` with reason `NoWorker` if the application has no live worker. This check runs before overlap handling and considers application-level liveness. Verify that workers also register the required handlers.

## Run every weekday at a local time

Place this code inside a producer method. `ValidateOrder`, `RecordOrder` and `Order` are defined in [getting started](getting-started.md).

```java
import io.pipelogiq.sdk.Pipelogiq;
import io.pipelogiq.sdk.core.client.CatchupPolicy;
import io.pipelogiq.sdk.core.client.OverlapPolicy;
import java.math.BigDecimal;

try (var client = Pipelogiq.connect("pipelogiq.yml")) {
  var schedule = client.schedule("weekday-orders")
      .cron("0 9 * * 1-5", "Europe/Tallinn")
      .overlapPolicy(OverlapPolicy.SKIP)
      .catchup(CatchupPolicy.ONE)
      .label("source", "scheduler")
      .stage(ValidateOrder.class, new Order("scheduled", new BigDecimal("10.00")))
      .stage(RecordOrder.class)
      .apply();
  System.out.println(schedule.name() + ": " + schedule.nextRunAt());
}
```

This requests 09:00 Monday–Friday in the named IANA zone. Cron has five fields (`minute hour day-of-month month day-of-week`), without a seconds field. Omitting the zone uses UTC. Server cron validation and DST behavior remain authoritative; do not assume a fixed 24-hour interval across DST transitions.

`.apply()` creates or updates the application-scoped, case-insensitive schedule name. Reapplying a definition is the upsert operation, not creation of an additional unnamed timer. Choose stable names and review intended changes before applying to production. `ScheduleResponse` exposes ID, status, kind, trigger, policy, definition version, health and next/last run information.

## Interval and one-shot triggers

Replace `.cron(...)` in the preceding recipe with one of these:

```java
import java.time.Duration;
import java.time.Instant;

// Separate alternatives on a schedule draft:
.every(Duration.ofMinutes(10))
.runOnceAt(Instant.now().plus(Duration.ofHours(1)))
```

These are chain fragments, not standalone Java statements. Intervals require whole seconds and a minimum of 10 seconds. One-shot times are `Instant` values in the future. Trigger setters replace the previous trigger on that draft. Persisted schedules contain the pipeline definition, not a fixed per-submission idempotency key or ambient trace snapshot.

## Overlap, missed runs and jitter

Choose policy explicitly when its behavior matters to the business; omitted fields use server defaults.

| API | Server v0.5.2 behavior |
| --- | --- |
| `OverlapPolicy.SKIP` | Skip an occurrence while an earlier scheduled pipeline is active |
| `OverlapPolicy.QUEUE` | Accepted, but cannot guarantee a cross-run wait. The scheduler stores a numeric dependency while dispatch matches stage names within one pipeline. |
| `OverlapPolicy.REPLACE` | Replace the active scheduled run according to server cancellation policy |
| `OverlapPolicy.ALLOW` | Allow concurrent runs |
| `CatchupPolicy.NONE` | Select the latest enumerated tick and skip earlier ones |
| `CatchupPolicy.ONE` | Select the latest enumerated tick and label it Catchup if earlier ticks were skipped |
| `CatchupPolicy.ALL` | Select the most recent bounded set of enumerated ticks in chronological order |

The server enumerates up to 1,000 missed ticks from the stored cursor, then replans from now after truncation. Jitter can shift the recorded firing time. Use zero for predictable time boundaries.

Use `.catchup(CatchupPolicy.ALL, 20)` to bound catch-up; explicit maximum must be 1–1000. `.jitter(Duration.ofSeconds(15))` requests a spread in firing time; jitter accepts whole seconds from 0 to 3600. The SDK sends policy, while the server decides actual scheduling and concurrency. Replacement does not forcibly terminate arbitrary worker code; external side effects still need idempotency.

## Manage schedules and inspect runs

Inside a method with an open client:

```java
var saved = client.schedules().get("weekday-orders");
var paused = client.schedules().pause("weekday-orders");
var resumed = client.schedules().resume("weekday-orders");
var manual = client.schedules().trigger("weekday-orders");
System.out.println("Triggered pipeline " + manual.pipelineId());
var history = client.schedules().history("weekday-orders");
for (var run : history.runs()) {
  System.out.println(run.raw()); // Select non-sensitive fields for real application logs.
}
// When the schedule should no longer run:
// client.schedules().archive("weekday-orders");
```

These are distinct management actions, shown together for discovery; call only the intended one in a real request handler. A trigger creates a run immediately through the server and optionally accepts an override for the first stage input: `trigger(name, order)`. It is not a definition update. Archive retains history; it is not deletion. Lifecycle/trigger eligibility is validated by the server.

List/history are paged. Use the returned cursor without interpreting it:

```java
import io.pipelogiq.sdk.core.client.ScheduleStatus;

String cursor = null;
do {
  var page = client.schedules().list(ScheduleStatus.ACTIVE, cursor, 50);
  page.schedules().forEach(item -> System.out.println(item.name()));
  cursor = page.nextCursor();
} while (cursor != null && !cursor.isBlank());
```

`history(name, cursor, limit)` uses the same paging shape with `runs()`. Limits are 1–200. Every management operation has an async counterpart. The [compilable schedule example](../examples/README.md) creates a real schedule when run; archive its named schedule when finished.
