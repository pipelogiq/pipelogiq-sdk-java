# Java SDK 0.5.0 release readiness — 2026-10-08

The stable Maven coordinates are `com.pipelogiq:pipelogiq-sdk:0.5.0`; all ten public libraries use the `com.pipelogiq` group while Java package names remain `io.pipelogiq.sdk.*`. The verified source baseline was commit `197f2cfc8a27dbfbcf32faaa266bf10363cbaec4`. The documentation-only release commit containing this report does not change Java, POM or runtime-resource sources.

Verification ran on macOS arm64 with Homebrew JDK 21.0.12.1 and Maven 3.9.16. Commands were executed sequentially from a clean `main` checkout. No artifact was signed or uploaded, and no release tag was created.

## Results

| Check | Result |
| --- | --- |
| Repository and version guards | Passed; parent, 12 modules, internal dependencies and worker diagnostics agree on stable `0.5.0` |
| Release/repository verification scripts | 37 tests passed |
| Maven `clean verify` without live configuration | 225 passed; 18 infrastructure-gated tests skipped and not counted as successful |
| Independent packaged consumers | 5 tests passed across two consumers; 10 binary/source artifacts and 11 POMs verified in an isolated Maven repository |
| Unsigned Central-format preview | 41 artifacts prepared; no signing credential used and nothing uploaded |
| Deterministic agent cookbook | Completed through the real handlers with five executed stages |
| Strict SDK Lab, pass 1 | 249 tests passed; 0 failures, errors or skips |
| Strict SDK Lab, pass 2 | 249 tests passed; 0 failures, errors or skips |
| Runnable worker/producer cookbook | Dedicated HTTP worker, submit/wait, validation failure, idempotency, cron trigger/history/pause/resume/archive all behaved as documented |

The clean Lab initially exposed a PostgreSQL bootstrap failure in the server while transferring legacy demo application access. Server commit `ab47a81` fixes the bind-parameter type and adds a real PostgreSQL regression. The server then passed its race-enabled suite, Pro-tag suite, vet, OpenAPI/version checks and frontend lint; a fresh Lab started successfully before both strict Java passes.

The two ordinary Lab passes exercised HTTP and AMQP workers, Redis and PostgreSQL stores, retry/failure behavior, the Spring worker and deterministic agent flows. Paid model providers, real Telegram delivery, production load and the separate .NET cross-language store process were outside this run. Earlier reports retain the cross-language and JDK 17 evidence; JDK 21 is one of the supported release JDKs.

Local ignored evidence is under `artifacts/lab-1655cf6a0153/` and `artifacts/release-preview/0.5.0/`. These paths are reproducible outputs rather than committed release sources.
