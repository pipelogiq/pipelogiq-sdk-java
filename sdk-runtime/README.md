# Default SDK facade (`com.pipelogiq:pipelogiq-sdk`)

Artifact: **`com.pipelogiq:pipelogiq-sdk:0.5.1`** on [Maven Central](https://central.sonatype.com/artifact/com.pipelogiq/pipelogiq-sdk). The source directory is named `sdk-runtime`; `pipelogiq-sdk-runtime` is not the artifact name.

```xml
<dependency>
  <groupId>com.pipelogiq</groupId>
  <artifactId>pipelogiq-sdk</artifactId>
  <version>0.5.1</version>
</dependency>
```

Use this dependency for ordinary plain Java 17+ applications. It includes core typed operations, YAML/environment configuration, and both HTTP (default) and AMQP transports. Documented minimum server: `v0.5.0` with migrations; tested with Community server `v0.5.2`. Spring, agents, persistent agent stores, and telemetry remain optional. Licensed under the [MIT License](../LICENSE).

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
| `.run()` | Block until shutdown, with the standalone shutdown hook |
| `Pipelogiq.connect(configOrPath)` | Construct an owned typed producer client |

Run workers as separate, continuously available services. Producers use `Pipelogiq.connect(...)` in their own process. `WorkerHandle`, `.build()` and `.start()` remain framework-integration APIs used by adapters such as the Spring starter and by SDK tests; ordinary worker applications use `.run()`. Supplied low-level API clients are borrowed. See [configuration](../docs/configuration.md), [worker lifecycle/DI](../docs/workers.md), [typed pipelines](../docs/workflows.md), and [runnable examples](../examples/README.md).
