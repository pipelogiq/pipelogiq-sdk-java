# Java SDK repository guidance

This repository contains the Java 17+ Pipelogiq SDK. The parent Maven reactor contains ten public libraries (`sdk-core`, `sdk-http`, `sdk-amqp`, `sdk-agent`, `sdk-redis`, `sdk-postgres`, `sdk-testing`, `sdk-runtime`, `sdk-spring-boot-starter`, `sdk-observability`) and two internal modules (`examples`, `integration-tests`). Keep wire contracts and storage formats interoperable with the .NET SDK.

## Build and verification

- Use the checked-in Maven wrapper and JDK 17 or 21; compile with Java 17 bytecode compatibility.
- Run `python3 scripts/release_versions.py`, `python3 -m unittest discover -s scripts -p 'test_*.py' -v`, and `./mvnw -B clean verify` for relevant changes.
- Run `python3 scripts/verify-packages.py` when packaging, dependencies, metadata or public APIs change. It builds an independent consumer against an isolated Maven repository.
- Live Lab and cross-language tests require the adjacent Lab environment and explicit configuration. Report skipped infrastructure tests honestly; do not claim they passed.
- Run Maven builds sequentially in a checkout: clean builds replace shared target directories and reports.

## Releases and repository hygiene

- Current release: `0.5.0`. Keep parent/module versions, SDK dependencies, worker diagnostics and current documentation consistent. Preserve historical preview evidence and external dependency versions.
- Follow `docs/releasing.md`. Local bundle preparation never uploads by default. Central staging requires a clean, committed, matching release tag, passing CI and the protected publishing environment.
- Do not commit generated `target`, `artifacts`, key files, Maven credential settings, private environment files or logs. Use environment secrets for publishing/signing credentials.
- Run `python3 scripts/check-repository.py` before preparing changes; the installed pre-commit hook validates staged content. Do not bypass the checks.
- Preserve unrelated dirty work. Do not create commits, tags, pushes or registry uploads unless explicitly requested for the current task.
