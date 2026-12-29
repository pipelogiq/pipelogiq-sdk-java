# OpenTelemetry integration (`com.pipelogiq:pipelogiq-sdk-observability`)

Artifact: **`com.pipelogiq:pipelogiq-sdk-observability:0.5.1`** on [Maven Central](https://central.sonatype.com/artifact/com.pipelogiq/pipelogiq-sdk-observability). Optional adapter; production dependencies use the OpenTelemetry API. Your application chooses, configures and closes the OpenTelemetry SDK/exporters. Licensed under the [MIT License](../LICENSE).

```xml
<dependency>
  <groupId>com.pipelogiq</groupId>
  <artifactId>pipelogiq-sdk-observability</artifactId>
  <version>0.5.1</version>
</dependency>
```

The [complete telemetry recipe](../docs/advanced-runtime.md#export-traces-and-metrics-through-opentelemetry) includes dependencies, an OTLP/gRPC exporter factory, agent observer registration and resource ordering.

```java
import io.pipelogiq.sdk.observability.OpenTelemetryAdapter;

// At startup: telemetry is your configured io.opentelemetry.api.OpenTelemetry instance.
var adapter = new OpenTelemetryAdapter(telemetry);
try (var installation = adapter.install()) {
  agent.observer(adapter.metricsObserver()); // Existing AgentRuntime; setter replaces its observer.
  // Start/await/close workers here before uninstalling the trace bridge.
}
```

Use builder `.observer(...)` to compose multiple observers, or explicitly compose when assigning a runtime observer. Trace bridge installation and agent metric registration are independent operations.

- Pipeline submission captures the current external span; workers create real `pipelogiq.stage` child spans and propagate actual IDs to nested submissions.
- Failed stages record error status. Exception type is recorded without arbitrary exception messages/stacks; approval waits remain successful waiting states.
- Agent counters/histograms include tool calls, approvals, budgets, sessions, tool count and estimated cost. `MetricsLifecycleObserver` still supplies a local snapshot.
- `install()` returns a reversible **process-wide** bridge registration; newest active registration wins and closing it restores the previous active bridge. It does not select a different provider automatically per worker.
- The adapter does not install exporters, a collector or HTTP/JDBC instrumentation. Application-created executor tasks require explicit context propagation.

Telemetry bridge failures do not replace business results. Closing an installation token does not close the application's OpenTelemetry instance. Stop workers before uninstalling tracing and closing/flushing exporters. In-memory exporter tests verify real spans/instruments; they do not prove delivery to your external collector.
