# Default SDK facade

Artifact: **`com.pipelogiq:pipelogiq-sdk:0.5.0`**. The directory is named `sdk-runtime`; `pipelogiq-sdk-runtime` is not the artifact name.

Use this dependency for ordinary plain Java applications. It includes core typed operations, YAML/environment configuration and both HTTP and AMQP transports. Spring, agents, persistent agent stores and telemetry remain optional.

```java
import io.pipelogiq.sdk.Pipelogiq;

// Inside main; stages/configuration are supplied by the getting-started example.
Pipelogiq.worker().config("pipelogiq.yml")
    .stages(ValidateOrder.class, RecordOrder.class).run();
```

The complete copyable application is in [getting started](../docs/getting-started.md). `Pipelogiq.connect(...)` creates a reusable typed producer client without starting a worker. Starting a worker does not submit pipelines.

| Method | Use |
| --- | --- |
| `PipelogiqConfig.load(path)` | Validate a file/resource plus environment overrides once |
| `PipelogiqConfig.fromEnvironment()` | Load standalone environment configuration |
| `Pipelogiq.worker().config(...)` | Select connection and transport settings |
| `.stages(...)` | Register classes with inferred inputs and stable annotation names |
| `.configure(worker -> ...)` | Add factories, explicit scopes or agent handlers |
| `.build()` | Construct an owned handle without connecting |
| `.start()` | Start and await readiness, returning an application-owned handle |
| `.run()` | Block until shutdown, with the standalone shutdown hook |
| `Pipelogiq.connect(configOrPath)` | Construct an owned typed producer client |

A closed worker cannot be restarted. Supplied low-level API clients are borrowed. See [configuration](../docs/configuration.md), [worker lifecycle/DI](../docs/workers.md), [typed pipelines](../docs/workflows.md), and [runnable examples](../examples/README.md).
