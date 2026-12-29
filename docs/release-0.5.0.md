# Java SDK 0.5.0 — release verification

Prepared on 2026-09-17. The parent POM, all seven libraries, examples, integration-test module and worker diagnostics use `0.5.0`, without preview or snapshot suffixes. Artifacts are built locally; Maven Central publication has not been performed.

This report preserves the original release evidence. Current local preparation and the remaining publication setup are documented in [releasing.md](releasing.md).

## Verified artifacts

- Seven binary JARs, seven source JARs, seven Javadoc JARs and eight POMs (including the parent): `artifacts/releases/0.5.0` (local path `../artifacts/releases/0.5.0/`).
- Release manifest with SHA-256 (local path `../artifacts/releases/0.5.0/manifest.json`).
- Independent package-consumer evidence (local path `../artifacts/releases/0.5.0/package-verification.json`). Both tests passed; all seven SDK modules were loaded from JARs in the isolated Maven repository, without project references. Java 17 bytecode was checked.
- Internal SDK dependency and parent versions resolve to `0.5.0`. Package verification reads the reactor version from the parent POM, so it cannot silently keep an old hardcoded preview version.

The local Maven repository remains available under `artifacts/maven-repository`. The release archive contains the same verified binary/source JARs, plus per-module Javadoc JARs. Registry metadata, namespace ownership, signing and publication are separate release operations.

## Executed checks

| Check | Result | Evidence |
| --- | --- | --- |
| Clean reactor and real Lab on JDK 17.0.20.1 | **182 passed, 0 failures/errors/skips** | Archived summary and XML (local path `../artifacts/releases/0.5.0/lab-ea93d8dc7930/`) |
| Clean reactor and real Lab on JDK 21.0.12.1 | **182 passed, 0 failures/errors/skips** | Archived summary and XML (local path `../artifacts/releases/0.5.0/lab-159f8723f5a9/`) |
| Independent installed-package consumer | **2 passed** | Log (local path `../artifacts/releases/0.5.0/package-verification.log`) |
| Verification scripts | **12 Python tests passed** | Log (local path `../artifacts/releases/0.5.0/sdk-release-0.5.0-java-python.log`) |
| .NET → Java → .NET session and memory exchange | **2 Java tests plus .NET write/read assertions passed**, real Redis and PostgreSQL | Log (local path `../artifacts/releases/0.5.0/sdk-release-0.5.0-cross-language.log`) |
| Module documentation | **7 Javadoc JARs generated** | Release archive and generation log (local path `../artifacts/releases/0.5.0/sdk-release-0.5.0-java-javadoc.log`) |

The full suites exercise live HTTP/AMQP workers, execution metadata, leases, context patches, retries, events, idempotency, dynamic append, cancellation, approvals, agents, stores and actual clock-driven cron/interval/once schedules. Model/provider and Telegram adapters use loopback fixtures; live provider accounts, delivery quality and sustained production load are not claimed. Java 25 has not been tested in this release run.

The cross-language fixture builds both SDKs' current source; installed-package behavior is separately checked by the package consumers and the .NET Lab. The joint 0.5.0 report (local path `../../pipelogiq-sdk-lab/docs/run-2026-09-17-0.5.0.md`) also records .NET packages and VesselOps.

Source fingerprint over sorted repository-relative Java and POM paths and contents, separated by zero bytes, excluding generated directories (115 files):

```text
4122f7689bd39970b6c15ec44bd023185b844343306f899ec36bf51779fc8c84
```

## Version and packaging recheck — 2026-09-18

At this recheck, before the subsequent repository metadata and publishing-profile preparation, the Java/POM fingerprint matched the original release above and all 29 archived artifact checksums matched the manifest. The release scripts now also reject non-stable or inconsistent versions and validate installed and embedded Maven metadata.

- JDK 21.0.12.1 / Maven 3.9.16 clean reactor: **162 passed, 16 infrastructure-gated skipped, 0 failures/errors**.
- Release-script regressions: **14 passed**.
- Fresh isolated package consumer: **2 passed**, seven binary/source JAR pairs and eight POMs verified as `0.5.0`.
- Fresh module documentation: **7 Javadoc JARs generated and checked**.

The recheck summary and logs (local path `../artifacts/release-check-2026-09-18/`) are separate from the original archive. Live Lab suites, cross-language exchange and JDK 17 were not rerun in this packaging check. No registry publication or release tagging was performed.

## Publishing preparation — 2026-09-18

The canonical GitHub remote, URL/SCM/developer metadata, signing profile, local bundle tooling and JDK 17/21 CI were subsequently added. POM and package hashes therefore differ from the original archive; runtime Java sources and public API behavior were unchanged.

- Fresh JDK 17 and JDK 21 reactor runs each reported **162 passed, 16 infrastructure-gated skipped, 0 failures/errors**.
- Independent consumers passed **2 tests on each JDK** against freshly installed packages.
- Release and repository guard regressions: **33 Python tests passed**; repository hygiene and the redacted source secret scan passed. The history guard returned successfully with no commits to inspect in this new repository. The release guards also cover GitHub Actions' canonical checkout URL and reject inconsistent Maven bundle coordinates.
- The unsigned Central-format preview contains **29 artifacts** with verified MD5, SHA-1, SHA-256 and SHA-512 checksums.
- The Maven signing profile was exercised with an ephemeral in-memory test key; **all 29 generated signatures were cryptographically verified**. No real publisher key was used, stored or uploaded.
- The effective child POM resolves the canonical repository URL/SCM, `v0.5.0` source tag and Pipelogiq developer metadata. Original archived artifacts still match all 29 recorded hashes.

Current Java/POM fingerprint (115 files): `939f732da5c1c65a760b33a112153fa0b5379a8afbeb8b5a34f74e7951cfa479`.

The readiness summary and logs (local path `../artifacts/release-readiness-2026-09-18/`) record these later checks. Maven Central returned 404 for all eight expected `0.5.0` POMs during the check. A real Central account/namespace, publisher signing key and protected GitHub environment still require external setup described in [releasing.md](releasing.md); no commit, tag, push, upload or public release was performed.

## Agent runtime and assistant compatibility recheck — 2026-11-23

Before the first public Central release, the candidate now includes state-aware tool availability,
strict decision parsing and bounded format repair, native OpenAI tool history, reasoning-effort
configuration, critic wire fixes, and sanitized worker/stage/provider diagnostics. See the
[agent documentation](../sdk-agent/README.md) and [troubleshooting](troubleshooting.md).

- JDK 17 clean reactor: **290 passed, 18 infrastructure-gated skipped, 0 failures/errors**.
- Release and repository verification scripts: **38 Python tests passed**.
- Fresh isolated Maven repository: **5 tests across two independent consumers passed**, with
  ten library binary/source pairs and eleven POMs checked.
- The adjacent Support application's JDK 21 `clean verify` used that isolated Maven repository,
  with no SDK project references: **47 tests passed, none skipped**. Tenant and HTTP integration
  tests used a disposable PostgreSQL 18 container; no production databases or live LLM were used.
- Support widget contract tests and production asset build passed.
- Diagnostic fixture adjustments were retested; repository hygiene and source/history secret
  scans passed without adding scanner exclusions.
- The unsigned Central-format bundle contains **41 verified artifacts**. Local preparation did
  not use signing credentials or upload packages.

The parent `0.5.0` POM still returned HTTP 404 from Maven Central at this check. The earlier
validated upload was built from `4d9cf8c` and does not contain these runtime changes; it must
not be used for this release. New signing, CI approval and staging must use the updated release
commit/tag. Public availability must be checked separately after Central publication.

## Reproduce locally

Run live agent suites sequentially with the adjacent Lab/VesselOps agent scenarios, since registered handler names share application queues. Do not run concurrent Maven builds in the same checkout.

```sh
python3 scripts/release_versions.py
JAVA_HOME=/path/to/jdk17 python3 scripts/run-lab.py
JAVA_HOME=/path/to/jdk21 python3 scripts/run-lab.py
python3 scripts/cross-language-stores.py --dotnet /path/to/dotnet8
python3 -m unittest discover -s scripts -p 'test_*.py' -v
python3 scripts/verify-packages.py
./mvnw -DskipTests -Dmaven.repo.local="$PWD/artifacts/maven-repository" \
  -pl sdk-http,sdk-amqp,sdk-redis,sdk-postgres,sdk-testing -am javadoc:jar
```

See [0.5.0 changes](../CHANGELOG.md), [feature parity](parity.md) and [Java/.NET differences](java-dotnet-differences.md). The [2026-09-16 preview report](validation.md) remains historical evidence for the earlier artifacts.
