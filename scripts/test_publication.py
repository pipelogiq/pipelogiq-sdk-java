"""Release gate and bundle checks, without credentials, network or repository mutations."""
import hashlib
import io
import json
from pathlib import Path
import subprocess
import tempfile
import unittest
from unittest.mock import patch
import zipfile

import check_publication as publication
import prepare_release
from release_versions import artifact_id, SDK_MODULES
from verify_release_bundle import verify_bundle


class PublicationGateTests(unittest.TestCase):
    def test_clean_matching_annotated_tag_is_required(self):
        cases = (
            ({}, None),
            ({("remote", "get-url", "origin"): "https://github.com/pipelogiq/pipelogiq-sdk-java"}, None),
            ({("remote", "get-url", "origin"): "https://github.com/pipelogiq/pipelogiq-sdk-java.git"}, None),
            ({("status", "--porcelain", "--untracked-files=all"): "?? unpublished.java"}, "clean"),
            ({("cat-file", "-t", "refs/tags/v0.5.0"): "commit"}, "annotated"),
            ({("rev-parse", "--verify", "refs/tags/v0.5.0^{commit}"): "other"}, "checked-out"),
            ({("remote", "get-url", "origin"): "git@github.com:other/repo.git"}, "canonical"),
            ({("remote", "get-url", "origin"): "https://github.com.evil.test/pipelogiq/pipelogiq-sdk-java"}, "canonical"),
            ({("remote", "get-url", "origin"): "https://github.com/pipelogiq/pipelogiq-sdk-java-extra"}, "canonical"),
            ({("merge-base", "--is-ancestor", "abc", "refs/remotes/origin/main"): None}, "Git check failed"),
        )
        defaults = {
            ("remote", "get-url", "origin"): "git@github.com:pipelogiq/pipelogiq-sdk-java.git",
            ("rev-parse", "--verify", "HEAD"): "abc",
            ("status", "--porcelain", "--untracked-files=all"): "",
            ("cat-file", "-t", "refs/tags/v0.5.0"): "tag",
            ("rev-parse", "--verify", "refs/tags/v0.5.0^{commit}"): "abc",
            ("merge-base", "--is-ancestor", "abc", "refs/remotes/origin/main"): "",
        }
        for overrides, failure in cases:
            def git(command, **kwargs):
                value = {**defaults, **overrides}[tuple(command[1:])]
                return subprocess.CompletedProcess(command, 1 if value is None else 0, stdout=value or "")
            with self.subTest(failure=failure), patch.object(publication, "verify_release_versions", return_value="0.5.0"), patch.object(publication.subprocess, "run", side_effect=git):
                if failure:
                    with self.assertRaisesRegex(SystemExit, failure):
                        publication.check_tag(Path("fixture"), "v0.5.0")
                else:
                    self.assertEqual("0.5.0", publication.check_tag(Path("fixture"), "v0.5.0"))

    def test_tag_input_cannot_select_another_release_or_be_a_git_option(self):
        for tag in ("0.5.0", "v0.5.0-preview.1", "v0.6.0", "--help", "v0.5.0;echo test"):
            with self.subTest(tag=tag), patch.object(publication, "verify_release_versions", return_value="0.5.0"), patch.object(publication.subprocess, "run") as git:
                with self.assertRaisesRegex(SystemExit, "exactly match"):
                    publication.check_tag(Path("fixture"), tag)
                git.assert_not_called()

    def test_environment_requires_real_reviewers_and_self_review_protection(self):
        for reviews, success in (
            ([], False),
            ([{"type": "required_reviewers", "prevent_self_review": True, "reviewers": []}], False),
            ([{"type": "required_reviewers", "prevent_self_review": False, "reviewers": [{"type": "User"}]}], False),
            ([{"type": "required_reviewers", "prevent_self_review": True, "reviewers": [{"type": "User"}]}], True),
        ):
            with self.subTest(rules=reviews), patch.dict(publication.os.environ, {"GITHUB_REPOSITORY": publication.REPOSITORY, "GITHUB_TOKEN": "fixture"}), patch.object(publication.urllib.request, "urlopen", return_value=io.BytesIO(json.dumps({"protection_rules": reviews}).encode())):
                if success:
                    publication.check_environment()
                else:
                    with self.assertRaisesRegex(SystemExit, "require reviewers"):
                        publication.check_environment()

    def test_unavailable_environment_fails_closed(self):
        with patch.dict(publication.os.environ, {"GITHUB_REPOSITORY": publication.REPOSITORY, "GITHUB_TOKEN": "fixture"}), patch.object(publication.urllib.request, "urlopen", side_effect=publication.urllib.error.URLError("unavailable")):
            with self.assertRaisesRegex(SystemExit, "Cannot verify"):
                publication.check_environment()


class ReleaseBundleTests(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.bundle = Path(self.temp.name) / "bundle.zip"

    def write_bundle(self, *, corrupt=False, missing=None, extra=False, signed=False, group_id="com.pipelogiq", library_group_id=None, parent_artifact_id="pipelogiq-sdk-parent", parent_version="0.5.0", repository_path="com/pipelogiq", dependency_group="com.pipelogiq", unnamed_module=None, blank_name=False):
        with zipfile.ZipFile(self.bundle, "w") as archive:
            for module in (*SDK_MODULES, "parent"):
                artifact = artifact_id(module)
                stem = repository_path + "/" + artifact + "/0.5.0/" + artifact + "-0.5.0"
                extensions = (".pom",) if module == "parent" else (".pom", ".jar", "-sources.jar", "-javadoc.jar")
                for extension in extensions:
                    name = stem + extension
                    if missing == extension and module == "core":
                        continue
                    metadata = "<name>SDK module</name>"
                    coordinates = f"<parent><groupId>{group_id}</groupId><artifactId>{parent_artifact_id}</artifactId><version>{parent_version}</version></parent>"
                    if library_group_id is not None:
                        coordinates += f"<groupId>{library_group_id}</groupId>"
                    if module == "parent":
                        coordinates = f"<groupId>{group_id}</groupId><version>0.5.0</version>"
                        metadata = "<url>https://github.com/pipelogiq/pipelogiq-sdk-java</url><name>SDK</name><description>SDK</description><licenses><license><name>MIT</name></license></licenses><developers><developer><name>Pipelogiq</name></developer></developers><scm><url>fixture</url><connection>fixture</connection><developerConnection>fixture</developerConnection><tag>v0.5.0</tag></scm>"
                    if module == unnamed_module:
                        start = metadata.index("<name>")
                        end = metadata.index("</name>", start) + len("</name>")
                        metadata = metadata[:start] + ("<name>  </name>" if blank_name else "") + metadata[end:]
                    dependencies = f"<dependencies><dependency><groupId>{dependency_group}</groupId><artifactId>pipelogiq-sdk-core</artifactId><version>0.5.0</version></dependency></dependencies>"
                    data = (f'<project xmlns="http://maven.apache.org/POM/4.0.0">{coordinates}<artifactId>{artifact}</artifactId>{metadata}{dependencies}</project>'.encode() if extension == ".pom" else b"fixture jar")
                    archive.writestr(name, data)
                    if signed:
                        archive.writestr(name + ".asc", "fixture signature presence only")
                    for algorithm in ("md5", "sha1", "sha256", "sha512"):
                        archive.writestr(name + "." + algorithm, "bad" if corrupt and module == "core" else hashlib.new(algorithm, data).hexdigest())
            if extra:
                archive.writestr("pipelogiq-sdk-examples-0.5.0.jar", b"fixture")

    def test_preview_has_exact_artifacts_and_matching_checksums(self):
        self.write_bundle()
        self.assertEqual(4 * len(SDK_MODULES) + 1, verify_bundle(self.bundle, "0.5.0", unsigned=True))
        with self.assertRaisesRegex(SystemExit, "missing signatures"):
            verify_bundle(self.bundle, "0.5.0")

    def test_missing_docs_extra_modules_and_corruption_are_rejected(self):
        for options in ({"missing": "-javadoc.jar"}, {"missing": "-sources.jar"}, {"extra": True}, {"corrupt": True}):
            with self.subTest(options=options):
                self.write_bundle(**options)
                with self.assertRaises(SystemExit):
                    verify_bundle(self.bundle, "0.5.0", unsigned=True)

    def test_signed_bundle_requires_all_signature_files(self):
        self.write_bundle(signed=True)
        self.assertEqual(4 * len(SDK_MODULES) + 1, verify_bundle(self.bundle, "0.5.0"))

    def test_every_published_pom_requires_its_own_nonblank_name(self):
        for module in (*SDK_MODULES, "parent"):
            for blank in (False, True):
                with self.subTest(module=module, blank=blank):
                    self.write_bundle(unnamed_module=module, blank_name=blank)
                    with self.assertRaisesRegex(SystemExit, "missing Central metadata: name"):
                        verify_bundle(self.bundle, "0.5.0", unsigned=True)

    def test_wrong_effective_group_or_parent_coordinates_are_rejected(self):
        for options in ({"group_id": "com.unrelated"}, {"library_group_id": "com.unrelated"}, {"group_id": "com.unrelated", "library_group_id": "com.pipelogiq"}, {"group_id": "io.pipelogiq"}, {"library_group_id": "io.pipelogiq"}, {"group_id": "io.pipelogiq", "library_group_id": "com.pipelogiq"}, {"parent_artifact_id": "unrelated-parent"}, {"parent_version": "0.4.0"}):
            with self.subTest(options=options):
                self.write_bundle(**options)
                with self.assertRaisesRegex(SystemExit, "coordinates"):
                    verify_bundle(self.bundle, "0.5.0", unsigned=True)

    def test_legacy_repository_layout_and_mixed_sdk_dependencies_are_rejected(self):
        cases = (
            ({"repository_path": "io/pipelogiq"}, "unexpected SDK artifacts"),
            ({"dependency_group": "io.pipelogiq"}, "dependency coordinates drift"),
            ({"dependency_group": "com.unrelated"}, "dependency coordinates drift"),
        )
        for options, error in cases:
            with self.subTest(options=options):
                self.write_bundle(**options)
                with self.assertRaisesRegex(SystemExit, error):
                    verify_bundle(self.bundle, "0.5.0", unsigned=True)

    def test_failed_preview_cannot_keep_a_stale_bundle_or_invoke_deploy(self):
        root = Path(self.temp.name)
        bundle = root / "artifacts/release-preview/0.5.0/pipelogiq-sdk-0.5.0.zip"
        bundle.parent.mkdir(parents=True)
        bundle.write_bytes(b"old bundle")

        def failed_build(command, **kwargs):
            self.assertNotIn("deploy", command)
            self.assertIn("verify", command)
            self.assertIn("-Dcentral.skipPublishing=true", command)
            self.assertIn("-Dgpg.skip=true", command)
            self.assertFalse(bundle.exists())
            return subprocess.CompletedProcess(command, 1)

        with patch.object(prepare_release, "verify_release_versions", return_value="0.5.0"), patch.object(prepare_release.subprocess, "run", side_effect=failed_build):
            with self.assertRaisesRegex(SystemExit, "Local release build failed"):
                prepare_release.prepare(root, unsigned=True)
        self.assertFalse(bundle.exists())


if __name__ == "__main__":
    unittest.main()
