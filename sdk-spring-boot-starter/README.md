# Spring Boot starter

Artifact: `com.pipelogiq:pipelogiq-sdk-spring-boot-starter:0.5.1`. Optional Spring Boot 3 integration; includes the default `pipelogiq-sdk` facade and both transports.

The starter binds `pipelogiq.*`, provides `PipelogiqApiClient` and typed `PipelogiqClient` beans, discovers registered `StageHandler` beans and manages their worker through Spring lifecycle. Without stage beans it creates a producer-only application. `@Stage` supplies a stable name; `@Component`, `@Bean` or `@Import` supplies the actual bean.

Use the [complete Spring guide](../docs/spring-boot.md) for configuration, producer injection, a working invocation-scope example and lifecycle customization. The [examples module](../examples/README.md) includes a runnable Spring worker.

| Scope | Ownership |
| --- | --- |
| Singleton | Shared application-owned handler; concurrent calls possible |
| Prototype stage | Fresh handler per attempt, destroyed after actual execution |
| `PipelogiqStageScope.NAME` | Whole invocation graph for beans declaring that scope; Spring destruction callbacks run when it closes |

Spring property-source precedence applies; the standalone environment override pass is not repeated. `pipelogiq.auto-startup` defaults to `true` and is Spring-only. Use explicit placeholders to share the documented standalone environment aliases. See [configuration differences](../docs/configuration.md#spring-boot-differences).

A standalone non-web Spring application needs `spring.main.keep-alive: true` (or another application lifetime owner), as shown in the guide. Background worker threads alone do not keep the JVM alive.

The starter does not automatically register an arbitrary `AgentRuntime` bean. A custom worker configuration can add agent handlers explicitly. Do not combine Spring worker management with standalone `.run()` or close the injected typed client per request.
