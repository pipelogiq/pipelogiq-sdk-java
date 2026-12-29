# Core API and execution contracts (`com.pipelogiq:pipelogiq-sdk-core`)

Artifact: **`com.pipelogiq:pipelogiq-sdk-core:0.5.1`** on [Maven Central](https://central.sonatype.com/artifact/com.pipelogiq/pipelogiq-sdk-core); Java package prefix: `io.pipelogiq.sdk.core`. Documented minimum server: `v0.5.0` with migrations; tested with Community server `v0.5.2`. Licensed under the [MIT License](../LICENSE).

```xml
<dependency>
  <groupId>com.pipelogiq</groupId>
  <artifactId>pipelogiq-sdk-core</artifactId>
  <version>0.5.1</version>
</dependency>
```

Most applications should depend on [`pipelogiq-sdk`](../sdk-runtime/README.md), which includes this module, configuration and both transports. Choose core directly for a producer/protocol integration that deliberately assembles its own dependencies; core does not provide the `Pipelogiq` YAML/worker facade or an HTTP/AMQP worker implementation.

## Public entry points

| Area | API | Guide |
| --- | --- | --- |
| Typed producer | `PipelogiqClient`, `PipelineDraft`, `PipelineOperations`, `StageOperations` | [Pipelines](../docs/workflows.md) |
| Shared contracts/responses | `client.StageRef`, `StageDefinition`, `PipelineResponse`, `StageResponse`, status enums | [Independent producers](../docs/workflows.md#share-contracts-between-producer-and-worker) |
| Schedules | `ScheduleDraft`, `ScheduleOperations`, typed pages/policies | [Schedules](../docs/schedules.md) |
| Stage execution | `execution.StageHandler`, `NoInputStageHandler`, `StageContext`, `StageResult`, `@Stage` | [Getting started](../docs/getting-started.md) |
| Registration/DI | `HandlerRegistry`, `WorkerRunner`, `StageScope` | [Workers](../docs/workers.md) |
| Low-level protocol | `api.PipelogiqApiClient`, `builders.*`, `PipelogiqOptions`, `Json` | [Compatibility](../docs/migration.md) |
| Tracing | `TraceContext`, bridge/scope SPI | [OpenTelemetry](../docs/advanced-runtime.md#export-traces-and-metrics-through-opentelemetry) |

For a programmatic producer without YAML:

```java
import io.pipelogiq.sdk.core.PipelogiqClient;
import io.pipelogiq.sdk.core.PipelogiqOptions;

// options is your validated PipelogiqOptions instance with API URL and application key.
try (var client = new PipelogiqClient(options)) {
  var current = client.pipelines().get(pipelineId); // Existing pipeline ID supplied by the caller.
  System.out.println(current.status());
}
```

This client owns the low-level client it creates. `new PipelogiqClient(existingApi)` borrows the supplied low-level client. Typed drafts reuse their owner; low-level builders constructed from options may own a separate client and should be closed. Keep asynchronous work within the owning client's lifetime.

Responses retain additive wire fields through defensive `raw()` copies. Low-level APIs intentionally expose Jackson nodes. Context conversion uses structural JSON, not CLR type reconstruction. See [Java/.NET differences](../docs/java-dotnet-differences.md) for compatibility boundaries.
