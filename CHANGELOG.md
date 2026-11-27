# Changelog

## 0.5.1 — 2026-11-27

- Keep HTTP/AMQP worker lifetimes alive after remote bootstrap, authentication and transport failures. Reconnect with a bounded 2–30 second exponential delay instead of terminating the worker.
- Rebootstrap rejected heartbeat sessions on HTTP 401/403 without bypassing authentication.
- Preserve explicit shutdown during reconnect backoff and bounded initial startup readiness.
- Add recovery regressions for rejected bootstrap, expired sessions, queue authorization and shutdown.

## 0.5.0 — 2026-09-17

The first stable Java SDK version, with ten Maven libraries targeting Java 17+. This change prepares local release packages; it does not publish them to Maven Central.

### Features

- `Pipelogiq.worker().config(...).stages(...).run()`: one default dependency, YAML/env configuration, HTTP/AMQP selection and SDK-owned lifecycle.
- Inferred handler input types, `NoInputStageHandler`, required context reads and stable `@Stage` wire names shared by workers and producers.
- Typed producer operations and cancellable async requests/waits; optional Spring Boot lifecycle/scopes and OpenTelemetry adapter.
- Production agent session/memory defaults, bounded previous history (24 turns), fluent configuration, typed observers and store/Telegram conveniences.
- State-aware tool availability, checked during discovery, scheduling and execution; opt-in strict model decisions and bounded durable format-repair retries.
- OpenAI reasoning-effort configuration and native tool-call history; readable critic proposals with usage accounting for rejected model responses.
- Bounded stage, worker and provider diagnostics with credential masking and structured failure metadata.

- Pipeline, event, log and schedule builders; idempotent creation, stage append, cancellation, approval resume and cron/interval/one-shot schedules.
- HTTP and RabbitMQ workers with execution leases, heartbeat, graceful shutdown, cooperative cancellation, publisher confirms and context patches.
- Plan-and-execute and ReAct agents; Anthropic, OpenAI and Ollama adapters, tools, OpenAPI/Swagger import, approvals, critic, usage budgets and Telegram integration.
- Redis/PostgreSQL session and memory stores compatible with .NET storage formats, plus a deterministic testing harness and independent package-consumer checks.
- Anthropic cache accounting, exact model-price lookup and midpoint-to-even cost rounding aligned with the audited .NET SDK.

### Release tooling

- Release checks reject preview/snapshot versions and mismatched module, internal dependency or worker diagnostic versions before Maven runs.
- Package verification checks all eleven installed POMs plus the ten libraries' embedded Maven metadata, in addition to binary/source JARs and independent consumer tests.
- Canonical GitHub URL/SCM and Pipelogiq developer metadata; a signing and Central staging profile with uploads disabled by default.
- JDK 17/21 CI, unsigned local release bundles, and protected manual Central staging with matching annotated tag, clean checkout, main ancestry and commit-pinned CI gates.
- [Release preparation](docs/releasing.md) documents the remaining external namespace, signing credential and protected-environment setup. No packages have been published.

### Migration from preview and .NET APIs

- Before the first Central publication, Maven group ID changed from `io.pipelogiq` to `com.pipelogiq` to match `pipelogiq.com`. Update parent and dependency coordinates for earlier local builds; Java package names and imports remain `io.pipelogiq.sdk.*`.
- All SDK artifacts, parent references and worker diagnostics now use `0.5.0`, without preview or snapshot suffixes. Update dependency coordinates when moving from the Java preview.
- Use explicit `PipelogiqOptions` or an API client; process-global API-key configuration is not part of the Java API.
- Use `addLabel` for classification and context methods for execution data. Java has no `keyword`/`withKeyword` aliases; legacy wire field names remain compatible with the server.
- Register stage classes directly with `@Stage` metadata, or use explicit typed factories. Java uses `Class<T>`, `CompletableFuture`, `AutoCloseable`, `Duration` and `Instant` rather than emulating .NET reflection, dependency-injection scopes or cancellation tokens.

See the [parity matrix](docs/parity.md), [Java/.NET differences](docs/java-dotnet-differences.md) and [0.5.0 verification report](docs/release-0.5.0.md). Earlier preview test evidence remains in [the historical report](docs/validation.md).
