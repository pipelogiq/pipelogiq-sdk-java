# Documentation and example verification — 2026-09-22

This report records the documentation refresh after the [SDK ergonomics verification](ergonomics-verification.md). It does not replace the earlier runtime, package or cross-language reports.

## Scope

- Root README, all ten public module READMEs, the documentation index, task guides, migration/parity guidance and release/source-maintenance instructions were reviewed and updated.
- Thirteen Java example source files cover a minimal worker/producer, diagnostic producer CLI, independent stage contracts, retries/context/dynamic stages, cron/interval/one-time schedules, Spring Boot, deterministic agents and explicit real-provider startup.
- The landing repository contains eleven Java guides and three runnable demo ZIPs plus a matching SDK source ZIP. Downloads are generated from these actual example sources by the landing repository's `scripts/build-java-downloads.py`; a SHA-256 manifest and `--check` detect stale archives.

## Executed checks

| Check | Result |
| --- | --- |
| SDK source ZIP installation | Passed with JDK 17, blank Maven settings and a fresh local repository; no previously installed Pipelogiq artifacts |
| Three extracted consumer projects | Plain Java, Spring Boot and agent projects compiled against those local packages |
| Complete Java classes extracted from Markdown | 37 classes across 12 SDK/site pages compiled with Java 17 compatibility, including Spring, agent tools, observers and OTLP setup |
| JUnit examples extracted from guides | Four tests passed, no failures/errors/skips |
| Standalone approval guide | Waiting, approved and rejected assertions passed |
| Offline agent harness | Passed on JDK 17 and 21 without a server or provider |
| Minimal `CreateOrder` | Completed against the local server on JDK 17 and 21; reusing its fixed key returned the same pipeline |
| Full JDK 17 reactor `clean verify` | 243 tests discovered: 225 passed, 18 infrastructure-gated skips, zero failures/errors |
| Final focused JDK 21 examples reactor | Thirteen example sources compiled; four example tests passed, dependencies green |
| Python verification scripts | 37 tests passed; stable release metadata and repository hygiene checks passed |
| Website | Production build, TypeScript, ESLint and link/anchor/download checks passed: 41 guides and 48 rendered routes |

The complete-class check supplies the dependencies and shared order classes explicitly referenced by each guide. It does not claim every illustrative method fragment is a standalone program.

## Live downloaded-example checks

The extracted demos ran against the already-running local SDK Lab with private environment configuration. API keys were not written into examples or reports. The CLI evidence contains 36 successful invocations, including help/cleanup commands; this is not a count of independent SDK unit tests.

- Plain HTTP and AMQP workers: successful order, repeated creation returning the same ID, expected `VALIDATION_ERROR` failure and context inspection.
- Spring HTTP and AMQP workers: bootstrap, successful orders, and process shutdown. Live execution exposed a headless-process exit; adding `spring.main.keep-alive: true` to the example configuration fixed it. No manual wait loop or shutdown hook was added.
- Workflow recipe: a transient first-attempt failure retried successfully, context propagated, and a dynamically appended fifth stage completed.
- Independent producer: the `StageRef` contract matched the separately registered worker stages.
- Schedules: cron and interval creation, get/pause/resume/manual trigger/history; one-time automatic execution completed. All schedules created by this verification were archived.

Browser checks covered desktop rendering, search navigation, copy-button feedback, table-of-contents navigation and the mobile navigation menu. At a 390-pixel viewport, code blocks scrolled within the page and the document did not overflow horizontally. The search icon now has an accessible name when its visible label is hidden on mobile.

## Evidence and boundaries

Local evidence is in ignored `artifacts/documentation-2026-09-22/`: build logs, extracted-guide compilation results, JUnit reports, redacted live CLI results and a machine-readable summary. The canonical runnable commands remain in [examples/README.md](../examples/README.md) and [testing.md](testing.md).

The infrastructure skips in the ordinary reactor were not counted as passes. Fresh CLI checks above cover the documented recipes; the broader Redis/PostgreSQL/cross-language SDK matrix remains recorded in the earlier ergonomics report. No paid model calls, real Telegram delivery, external OTLP collector delivery, production load testing, registry publication or production website deployment occurred in this refresh. PowerShell equivalents were reviewed, but execution used macOS.
