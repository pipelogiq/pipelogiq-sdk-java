# Java SDK ergonomics — verified 2026-09-22

The Java SDK now provides the recommended `com.pipelogiq:pipelogiq-sdk:0.5.0` dependency. A plain worker needs configuration, stage classes and `Pipelogiq.worker().config(...).stages(...).run()`. Both transports are included. Spring Boot and OpenTelemetry are separate optional adapters. Existing low-level clients, builders and runners remain available; duplicate handler registration now fails explicitly.

No commit, tag, push or registry upload was performed. The older [0.5.0 report](release-0.5.0.md) preserves its historical evidence; it does not describe these newly changed artifacts.

## Executed verification

| Check | Result | Evidence |
| --- | --- | --- |
| Final clean reactor with real Lab on JDK 17 | **245 passed**, no errors or skips | Summary and XML (local path `../artifacts/lab-751210796c1a/`), log (local path `../artifacts/ergonomics-2026-09-22/lab-jdk17-final.log`) |
| Final clean reactor with real Lab on JDK 21 | **245 passed**, no errors or skips | Summary and XML (local path `../artifacts/lab-0f9cb6acf138/`), log (local path `../artifacts/ergonomics-2026-09-22/lab-jdk21-final.log`) |
| Two earlier consecutive Lab passes on JDK 21 | **241 passed per pass**, no errors or skips; before adding the final review regressions and Spring Lab tests | Archived results (local path `../artifacts/lab-3c6f2065ff14/`) |
| Final JDK 21 `clean verify` without Lab environment | **221 passed, 18 infrastructure-gated skipped**, no failures/errors | Reports (local path `../artifacts/ergonomics-2026-09-22/jdk21-reports/`), log (local path `../artifacts/ergonomics-2026-09-22/jdk21-verify.log`) |
| Independent consumers on JDK 17 and 21 | **5 passed on each JDK**; ten installed binary/source libraries and eleven POMs checked | Manifest (local path `../artifacts/ergonomics-2026-09-22/package-verification.json`), log (local path `../artifacts/ergonomics-2026-09-22/package-verification.log`) |
| .NET → Java → .NET store exchange | **2 Java tests plus .NET assertions passed**, real Redis and PostgreSQL | Log (local path `../artifacts/ergonomics-2026-09-22/cross-language.log`) |
| Release/verification/repository scripts | **37 Python tests passed** | Log (local path `../artifacts/ergonomics-2026-09-22/python-tests.log`) |
| Unsigned local Central-format bundle | **41 artifacts**, checksums validated: ten binary/source/Javadoc sets and eleven POMs | Bundle (local path `../artifacts/release-preview/0.5.0/pipelogiq-sdk-0.5.0.zip`), build log (local path `../artifacts/ergonomics-2026-09-22/bundle-build.log`) |

The two store interop tests are intentionally excluded from the ordinary Lab runner and executed by the separate cross-language process. Skipped infrastructure tests in an unconfigured build are not counted as successful tests. Maven operations ran sequentially. Repository hygiene, the redacted source secret scan and `git diff --check` passed.

## Coverage of the simplified API

- The standalone process test launches an actual child JVM and sends SIGTERM; readiness and server shutdown notification are checked without an application shutdown hook.
- Configuration tests cover placeholders, environment precedence, duration validation, invalid/duplicate properties and errors that do not expose credential values.
- Plain facade Lab tests load a YAML file, register the same annotated classes for HTTP and AMQP, submit typed pipelines, pass typed context, use the shared stage client, check idempotency and manage cron schedules. AMQP uses bootstrap-supplied connection settings with no broker override.
- Real Spring Boot applications discover the auto-configuration, inject stage dependencies, run through HTTP and AMQP, dispose the invocation graph and stop the worker when the context closes. Separate fixtures cover producer-only applications, JDK/CGLIB scoped proxies, prototypes and failed construction.
- Typed API fixtures cover async cancellation, bounded polling, unknown/additive response fields, primitive/generic stage references, ownership and standalone event/log operations. Independent review found and fixed a swallowed malformed-status error and primitive class-token validation.
- Agent tests cover production session/memory defaults, the 24-turn prior-history limit, explicit stateless operation, typed observers and deterministic multi-run behavior. OpenTelemetry tests export real spans and metrics into test readers and verify parent links, matching IDs, scope restoration and telemetry-failure isolation.
- Independent package verification ran on both JDKs and includes a consumer with **only `pipelogiq-sdk` plus test JUnit**. It compiles and exercises YAML, class registration, both worker configurations and typed submission from installed JARs, without reactor/project references. Another consumer verifies all ten libraries, Java 17 bytecode and packaged agent behavior.

The full existing Lab suite also covers retries, failures, leases, cancellation, approvals, dynamic stages, events, sensitive context and actual cron/interval/one-shot firing. Paid providers, real Telegram delivery, production load and external collector delivery were not exercised; their protocol adapters use local fixtures. No stronger exactly-once or arbitrary-thread cancellation guarantee is implied.

## Reproduce

Run these sequentially with the adjacent SDK Lab already available:

```sh
JAVA_HOME=/path/to/jdk17 python3 scripts/run-lab.py
JAVA_HOME=/path/to/jdk21 python3 scripts/run-lab.py
JAVA_HOME=/path/to/jdk21 python3 scripts/cross-language-stores.py --dotnet /path/to/dotnet8
JAVA_HOME=/path/to/jdk17 python3 scripts/verify-packages.py
JAVA_HOME=/path/to/jdk21 ./mvnw -B clean verify
JAVA_HOME=/path/to/jdk21 python3 scripts/prepare_release.py --unsigned
python3 -m unittest discover -s scripts -p 'test_*.py' -v
python3 scripts/check-repository.py
python3 scripts/check-secrets.py
```

The machine-readable summary (local path `../artifacts/ergonomics-2026-09-22/summary.json`) records the source fingerprint and per-run results. Source fingerprint covers 194 eligible Java/POM/runtime-resource files, sorted by repository-relative path; each path and content are separated by zero bytes:

```text
f02a3747deefd82faa9a5fc90a5223aaab11204dfe0448c1e135e0f630908b2a
```

Build logs, packages and XML reports are local ignored artifacts. The commands above reproduce them; they are not part of the source commit.
