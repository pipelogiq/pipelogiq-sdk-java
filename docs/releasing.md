# Preparing and staging Java SDK 0.5.1

For a step-by-step Russian guide covering Central registration, DNS verification, signing keys, GitHub environment setup and releasing an annotated Git tag, see [Maven Central setup and tag-based release](maven-central-setup.ru.md). The current publishing workflow requires a manual dispatch from `main` with the tag as input, followed by manual publication in Central Portal; pushing the tag triggers CI only.

The parent, ten public libraries, examples, integration tests and worker diagnostics use stable `0.5.1`. Maven artifacts use group ID `com.pipelogiq`, matching the `pipelogiq.com` domain; Java packages remain `io.pipelogiq.sdk.*`. The canonical remote is `git@github.com:pipelogiq/pipelogiq-sdk-java.git`. The POM includes this repository's URL/SCM and the existing MIT copyright holder, Pipelogiq, as developer/organization metadata. No individual identity or email address is invented.

Release tooling is configured. Local preparation does not create a tag, upload to Central or publish a public release. Publication requires a reviewed commit on remote `main` and its matching release tag; the guards reject an unborn repository or missing remote refs.

## Local checks and package preview

Run Maven builds sequentially in this checkout with JDK 17 or 21. These commands do not upload anything:

```sh
python3 scripts/check-repository.py
python3 scripts/release_versions.py
python3 -m unittest discover -s scripts -p 'test_*.py' -v
./mvnw -B clean verify
python3 scripts/verify-packages.py
python3 scripts/prepare_release.py --unsigned
```

`release_versions.py` rejects preview/snapshot versions and mismatched parent, module, internal dependency or worker diagnostic versions. `verify-packages.py` builds two independent consumers: one covers all ten installed libraries, and one depends only on the recommended `pipelogiq-sdk` package. It requires all five consumer tests to execute, checks Java 17 bytecode and validates installed and embedded Maven metadata. Its clean builds replace module test reports; preserve reactor reports before running it. CI archives the reports first.

`prepare_release.py` runs Maven `verify` with the release profile and creates a standard Central-layout ZIP under `artifacts/release-preview/0.5.1/`. It checks exactly eleven POMs and ten binary/source/Javadoc JAR sets, plus all generated checksums. `--unsigned` uses no signing credentials and produces a preview that cannot be published. Omit the flag only when signing credentials are available; the result still remains local. The release profile also sets `central.skipPublishing=true` by default, but the preview script never invokes `deploy`.

The local bundle is assembled separately because Central plugin 0.11.0 skips module staging entirely when `skipPublishing=true`. That setting alone does not produce a local ZIP for this multi-module reactor.

CI runs the version/repository/secret gates, Python regressions, clean reactor tests, package consumers and unsigned preview on JDK 17 and 21. Live Lab tests remain environment-gated and are skipped in ordinary CI. Use the commands in [testing](testing.md) for infrastructure and cross-language coverage; skipped tests are not passes. The [facade verification report](ergonomics-verification.md) records the later runtime checks; [release verification](release-0.5.0.md) retains the original historical package evidence.

## Documentation and example release checks

Follow the [documentation index](index.md) and run the [complete examples](../examples/README.md) before making a release available. Check the simple worker, typed producer, validation failure, idempotency replay, schedule cleanup and deterministic agent harness. A source version is not proof that the same coordinates are downloadable from Central.

Check the [Developers page](https://pipelogiq.com/developers/) and Java installation guide against the current Maven coordinates. In `pipelogiq-landing` run `npm run build` and `npm run check:indexing`. The bundled source archive and demo ZIPs preserve the original `0.5.0` examples. Keep their versions and checksums intact. For a new archive, regenerate it from its source project and compile an extracted consumer before updating any download link. Use `com.pipelogiq:pipelogiq-sdk` for standalone consumers.

## Protected manual staging

The `Stage Java SDK in Maven Central` workflow is manual and can only run from `main` in the canonical GitHub repository. It requires an existing annotated tag exactly matching the POM version, a clean checkout and a tagged commit contained in `origin/main`. Preflight resolves the commit once; both CI and the staging job use that exact SHA, so a moved tag cannot substitute a different build after testing.

Before signing credentials are available, the workflow queries the `maven-central` environment and requires configured reviewers with self-review disabled. A missing, inaccessible or unprotected environment stops the workflow. Repository administrators should also protect `main` and release tags against force pushes, deletion and unreviewed changes.

After all checks pass and the environment review completes, Maven signs the parent and ten public libraries and uploads them through Central plugin 0.11.0. `autoPublish=false` and `waitUntil=validated` leave the deployment pending in the Central Portal. Public publication is a separate maintainer action after examining Portal validation and the staged files. The workflow does not create tags, push commits or automatically make a Central deployment public. Examples and integration-test modules are excluded from publication.

## Recovering from Central validation errors

`Project name is missing` means the uploaded module POM needs its own nonblank
`<name>`. The parent's name is not inherited. Every public module must declare it;
the local bundle verifier checks this before the CI staging job runs.

If Central accepts the upload but rejects validation, the artifacts have not been
published. Fix the source POMs, run the package and unsigned-bundle checks, and
commit the fix before retrying a release. Re-running the old workflow with its
unchanged release tag rebuilds the old POMs. The next release tag must resolve to
the corrected commit and match its POM version; do not silently move an existing
tag. Check the failed deployment in Central Portal before submitting another one.

## External setup still required

The following state must exist outside the checkout before staging can succeed; local builds do not prove it:

1. The initial reviewed commit, `main` branch, CI configuration and annotated `v0.5.1` tag must be present on GitHub. Creating or pushing them is a separate release operation.
2. An authorized Central account must verify ownership of the **`com.pipelogiq` namespace**. Add the Portal's verification value as a DNS TXT record at the root of **`pipelogiq.com`**, wait for it to resolve, then request verification in Central Portal. GitHub access alone does not establish ownership of this reverse-DNS namespace. Changing the POM does not register or verify the namespace.
3. Configure the protected GitHub environment `maven-central` with reviewers and prevent self-review, then add the secrets below. The workflow token needs Actions read permission to inspect environment protection.
4. The signing key must belong to the authorized publisher and its public key must be discoverable as required by Central. The local unsigned preview does not verify a real signing key or a remote Portal deployment.

| Environment secret | Purpose |
| --- | --- |
| `MAVEN_CENTRAL_USERNAME` | Central Portal user-token username |
| `MAVEN_CENTRAL_PASSWORD` | Central Portal user-token password |
| `MAVEN_GPG_KEY` | Exported OpenPGP secret key for the Maven GPG plugin's Bouncy Castle signer |
| `MAVEN_GPG_PASSPHRASE` | Signing-key passphrase |
| `MAVEN_GPG_KEY_FINGERPRINT` | Exact fingerprint of the authorized signing key |

The signing plugin reads these variables in memory; do not put private keys, tokens or populated Maven settings into the repository. For local signed preparation, export the `MAVEN_GPG_*` variables from your secret manager and run `python3 scripts/prepare_release.py`. No Central token is needed for that local command.

The workflow generates Maven settings using environment references and supplies publishing/signing credentials only to the protected staging step. No workflow or settings file contains a real token.

Follow [Central publishing requirements](https://central.sonatype.org/publish/requirements/), [namespace registration](https://central.sonatype.org/register/namespace/), [the Central Maven plugin](https://central.sonatype.org/publish/publish-portal-maven/) and [Maven GPG signing](https://maven.apache.org/plugins/maven-gpg-plugin/sign-mojo.html). Registry validation and actual artifact availability must be verified after the authorized staging/publication actions.

## Historical evidence

Before the first Central publication, Maven coordinates were changed from `io.pipelogiq` to `com.pipelogiq` to match the project's domain. Earlier local packages and dated reports retain their original coordinates. Rebuild local packages and update consumer dependencies to `com.pipelogiq`; Java imports remain compatible. New Central bundles must use `com/pipelogiq/` repository paths throughout.

`artifacts/releases/0.5.0` preserves the original 2026-09-17 artifacts and verification. Later repository metadata and publishing-profile changes alter POMs and package hashes; current previews are kept separately. Do not overwrite archived results or relabel preview artifacts. External dependency versions remain independent of the SDK's `0.5.1` version.
