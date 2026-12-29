# Java SDK documentation

This guide describes Java SDK **`0.5.1`** for Java 17+ (`com.pipelogiq` on [Maven Central](https://repo.maven.apache.org/maven2/com/pipelogiq/); Java imports use `io.pipelogiq.sdk.*`). All ten library modules resolve directly from Maven Central; source-build instructions (`./mvnw install`) remain available in the [root README](../README.md#build-from-source-optional) for offline work or local SDK modifications.

## Learning path

1. [Getting started](getting-started.md): create a complete order worker and submit its first pipeline.
2. [Configuration](configuration.md): connect to your application and choose a transport.
3. [Pipelines](workflows.md): pass typed data, classify failures, configure retries and manage execution.
4. [Workers](workers.md): dependency injection, dedicated service lifecycle and cancellation.
5. [Schedules](schedules.md): cron, interval and one-shot execution managed by the server.
6. [Testing](testing.md): test business logic, agents, transports and deployed services at the right layer.

## Choose an application style

| Application | Start with | Who owns execution? |
| --- | --- | --- |
| Standalone plain Java worker | `pipelogiq-sdk`, [getting started](getting-started.md) | `Pipelogiq.worker().config(...).stages(...).run()` owns process lifecycle |
| Spring Boot 3 service | `pipelogiq-sdk-spring-boot-starter`, [Spring guide](spring-boot.md) | Spring starts/stops the worker and owns beans |
| Producer that only submits/manages work | `Pipelogiq.connect(...)`, [typed operations](workflows.md) | Application owns a reusable client; no worker is required in that process |
| Agent worker | Add `pipelogiq-sdk-agent`, [agent guide](advanced-runtime.md) | Same worker lifecycle; the agent adds its six handlers |

The Pipelogiq server must already be available. A producer creates durable work; a worker executes registered stage handlers; connection configuration identifies the application and transport. Installing an SDK does not start a server or create an application API key.

## Find a recipe

| Task | Guide |
| --- | --- |
| Environment overrides and secret placeholders | [Configuration reference](configuration.md) |
| Input contracts shared without worker implementations | [StageRef contracts](workflows.md#share-contracts-between-producer-and-worker) |
| Required context, sensitive values and deletion | [Execution context](workflows.md#pass-data-through-context) |
| Retries, terminal errors, timeouts and side-effect idempotency | [Failure handling](workflows.md#classify-failures-and-configure-retries) |
| Append work, wait, approve, reject or cancel | [Typed operations](workflows.md#manage-running-pipelines) |
| Inject a service per attempt or per application | [Worker dependency injection](workers.md#inject-dependencies) |
| Let Spring discover stages and dispose their dependencies | [Spring scopes](spring-boot.md#choose-bean-lifetimes) |
| Run weekdays at a local time | [Cron schedules](schedules.md) |
| Configure agent tools, providers and budgets | [Agent reference](../sdk-agent/README.md) |
| Persist conversations or add Telegram and telemetry | [Advanced integrations](advanced-runtime.md) |
| Write deterministic agent tests without a model account | [Testing](testing.md#test-agent-decisions-without-a-provider) |
| Port a .NET or older Java integration | [Migration](migration.md), [differences](java-dotnet-differences.md), [parity matrix](parity.md) |
| Diagnose a worker that starts but processes no work | [Troubleshooting](troubleshooting.md) |

[Compilable examples](../examples/README.md) are the canonical source projects. Guide fragments identify the method or existing example in which they belong; they are not all independent applications.

## Module references

[Runtime facade](../sdk-runtime/README.md) · [Core](../sdk-core/README.md) · [HTTP](../sdk-http/README.md) · [AMQP](../sdk-amqp/README.md) · [Spring](../sdk-spring-boot-starter/README.md) · [Agent](../sdk-agent/README.md) · [Redis](../sdk-redis/README.md) · [PostgreSQL](../sdk-postgres/README.md) · [OpenTelemetry](../sdk-observability/README.md) · [Testing](../sdk-testing/README.md).

## Maintainers and evidence

[Release procedure](releasing.md), [Central registration and GitHub publishing](maven-central-setup.ru.md), [repository hygiene](source-hygiene.md).

The [documentation and examples verification](documentation-verification.md) records the current documentation refresh checks separately from SDK implementation evidence.

The [September 22 ergonomics verification](ergonomics-verification.md) is dated execution evidence, not a promise that a later checkout has been tested. [Initial 0.5.0 release verification](release-0.5.0.md) and [earlier validation](validation.md) retain their original versions and counts. Their local artifact links require the corresponding ignored reports; those artifacts are not distributed as source documentation.
