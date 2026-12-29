# Local validation — 2026-09-16

This is the historical report for the preview packages. Version numbers, source fingerprints and evidence below belong to that run; verification of release `0.5.0` is recorded separately in [the release report](release-0.5.0.md).

The Java SDK is implemented as seven Maven libraries, with separate compilable examples and integration tests. It is a local preview, `0.5.0-preview.1-SNAPSHOT`; no Maven Central or NuGet publication was performed.

## Final executed checks

| Check | Result | Evidence |
| --- | --- | --- |
| Clean reactor on JDK 17.0.20.1, including real SDK Lab | **182 passed, 0 failures/errors/skips** | `artifacts/lab-f1cdbc38a1c3/summary.json` and per-suite XML |
| Clean reactor on JDK 21.0.12.1, same final source | **182 passed, 0 failures/errors/skips** | `artifacts/lab-c9cf0b6b4365/summary.json` and per-suite XML |
| Earlier complete runs before final pricing parity refinements | 151 on JDK 17 + 151 on JDK 21, all passed; earlier 149 also passed | `artifacts/lab-435f2f2b1020/`, `artifacts/lab-d25502c9c7d1/`, `artifacts/lab-62c847638b5c/` |
| Real .NET → Java → .NET storage exchange | **2 Java checks passed plus independent .NET write/read assertions**, repeated three times during development/final verification | `scripts/cross-language-stores.py`; final log in `artifacts/final-verification` |
| Independent Maven consumer | **2 passed**, all seven modules loaded from JARs in an isolated repository; bytecode version 61 checked | `artifacts/package-verification.json` and `artifacts/package-verification.log` |
| Binary and source packages | **7 JARs + 7 source JARs**, SHA-256 recorded | `artifacts/maven-repository/io/pipelogiq/` |
| Aggregate Javadoc | Generated successfully | `target/reports/apidocs/index.html` |
| .NET source regression after Anthropic pricing fix | **181 passed, 0 skipped** with Lab Redis/PostgreSQL | `artifacts/final-verification/java-sdk-dotnet-regression-live.log` |
| Refreshed .NET NuGet packages and VesselOps | **256 × 6 SDK tests**, 10 Lab scenarios, 15 VesselOps pipelines, Core 32 × 2, two Docker builds; local `.2` packages verified | Package refresh report (local path `../../pipelogiq-sdk-lab/docs/run-2026-09-16-refresh.md`) |
| Verification-script regressions | **11 Python tests passed**, including stale/no-test/skip/failure cases | `python3 -m unittest discover -s scripts -p 'test_*.py' -v` |
| Real Maven negative checks | Nonexistent selected test and `MAVEN_ARGS=-DskipTests` consumer both rejected; old PASS manifest removed | `artifacts/final-verification/negative-*.log` |
| Go API/store after rejected-approval fix | Full `-race -count=2` passed twice, focused new regressions `-race -count=3`; includes migrated real PostgreSQL | Adjacent server store tests and active Lab server rebuild |

Machine-readable final totals: `artifacts/final-verification/summary.json`.

Final Java suite breakdown: core 26, HTTP runtime 14, AMQP runtime 6, agent 90, Redis 9, PostgreSQL 8, testing harness 17, live integration 12. The separate cross-language lifecycle tests are deliberately excluded from the ordinary Lab reactor and run through their .NET/Java/.NET orchestrator. They are not counted as skipped passes.

The source fingerprint over sorted repository-relative Java source and `pom.xml` paths and contents, each separated by a zero byte, is:

```text
4f08bc1bbb5797a4a0e9cca499c54b90eae3807a3f696f1bbd3696e0cc518a95
```

It excludes generated `target`, `artifacts`, `.tools`, `bin`, `obj` and `.git` directories. 115 source/POM files were included. Packaged JAR hashes are recorded separately in the package manifest.

## What the live runs exercised

- Real HTTP and RabbitMQ workers: bootstrap, online heartbeat, typed handlers, fresh factory lifecycle, leases, execution identifiers, context changes/tombstones, sensitive redaction, idempotent creation, retry and dynamic append.
- Standalone events and mixed action → event → action pipelines, application logs and graceful shutdown.
- Schedule upsert stability, pause/resume/archive, manual trigger/history, plus actual clock-driven cron, interval and one-shot firing.
- Terminal validation errors, timeouts, cooperative cancellation, parallel branch execution/context merge, ordinary approval, duplicate/conflicting approval, rejection and external append.
- Plan/execute and ReAct agents, native tool calls, sessions, notifications, approved and rejected mutation batches, critic revision and terminal budget limits.
- Real Redis/PostgreSQL namespaces, TTL/expiry, no refresh on reads, reconnect/readback, cleanup and backend-specific duplicate semantics.

Local HTTP fixtures exercise the production Anthropic/OpenAI/Ollama adapters, model routing, provider-native tool calls, prompt/cache handling, attachments, usage/cost estimates, HTTP tools/auth/parameter validation, OpenAPI JSON/YAML/Swagger, Telegram API errors and callback ownership checks. These are actual adapter implementations connected to controlled peers, not success placeholders.

## Defects found and fixed during this port

1. Worker session `Authorization` shadowed the application's API key at HTTP gateway endpoints. Session authentication now uses `X-Worker-Session` while preserving `X-API-Key`.
2. RabbitMQ Java interprets a trailing slash in an AMQP URI as the empty vhost. The SDK normalizes the default-vhost form while preserving explicit vhosts.
3. Server-owned handler queues appear lazily. Worker readiness no longer deadlocks waiting for a queue whose first job cannot be submitted until readiness completes; missing subscriptions are retried and reported.
4. The worker now confirms an online heartbeat before completing `awaitReady`; AMQP can still report `degraded` while waiting for lazily created handler queues. Idle HTTP queues cannot occupy every execution slot.
5. Lease loss/cancellation races could requeue a delivery already fenced out. The runtime suppresses late results and classifies the delivery consistently.
6. Generic rejected approvals could leave a server pipeline permanently `Pending`. The server now finalizes blocked workflows while preserving independent in-flight/executable branches and explicit failure continuations.
7. Anthropic reports uncached input and cached input separately. The .NET cost calculation subtracted cached reads a second time; both SDK sources now calculate disjoint categories correctly. The .NET regression includes a cache-heavy response that previously produced a negative estimate. The fix is included in local package version `0.5.0-lab.20260916.2`. All three package-based suites passed six times (256 tests each, Debug/Release), and VesselOps passed 15 business pipelines and both Docker builds with those exact packages. Version `.1` remains unchanged.
8. Additional agent regressions cover budget limits crossed by the final answer, typed tools, critic fail-closed behavior, and numeric/PascalCase .NET payload compatibility.
9. Final parity review found different unknown-model price lookup and midpoint rounding. Java now matches the audited .NET exact case-insensitive tables, provider-specific fallback and rounding to six decimal places with ties to even; 31 extra provider fixture cases cover known models, case variants, unknown names and midpoint values.
10. Verification scripts could count old reports from unselected modules or claim an unexecuted consumer test. They now clear previous reports, validate XML counters against actual test cases, reject failures/skips/flaky attempts, and require exactly two consumer tests before writing a fresh package manifest.

## Scope and limits

No external paid Anthropic/OpenAI account, real Ollama model or live Telegram bot was used. External delivery/model quality, provider availability, model-specific billing and sustained production load are not claimed. Worker cancellation remains cooperative. Store calls are synchronous Java APIs. Server policy combinations beyond the exercised scenarios rely on the server's own tests.

The API intentionally uses Java records/factories and JSON response trees rather than copying every .NET CLR type. See [parity](parity.md) and [Java/.NET differences](java-dotnet-differences.md) for the public mapping and boundaries.

## Reproduce

Run sequentially against the adjacent, running SDK Lab; concurrent Maven builds must not share module `target` directories.

```sh
JAVA_HOME=/path/to/jdk17 python3 scripts/run-lab.py
JAVA_HOME=/path/to/jdk21 python3 scripts/run-lab.py
python3 scripts/cross-language-stores.py --dotnet /path/to/dotnet
python3 scripts/verify-packages.py
python3 -m unittest discover -s scripts -p 'test_*.py' -v
./mvnw -DskipTests javadoc:aggregate
```

The Lab runners validate loopback destinations and keep credentials in process environments. Reports and packages are ignored by Git and stay local. The server and infrastructure remain running for inspection.
