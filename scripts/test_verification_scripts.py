"""Verification-runner regressions; entirely temporary files and mocked subprocesses, no Maven."""
import contextlib
import importlib.util
import io
import json
import pathlib
import subprocess
import sys
import tempfile
import unittest
from unittest.mock import patch
import xml.etree.ElementTree as ET
import zipfile

SCRIPTS = pathlib.Path(__file__).resolve().parent
sys.path.insert(0, str(SCRIPTS))
from verification_reports import ReportValidationError, successful_reports


def load_script(name):
    spec = importlib.util.spec_from_file_location(name.replace("-", "_"), SCRIPTS / (name + ".py"))
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


LAB = load_script("run-lab")
PACKAGES = load_script("verify-packages")


def write_report(directory, statuses=(None, None), name="example.FreshTest"):
    directory.mkdir(parents=True, exist_ok=True)
    root = ET.Element("testsuite", {
        "name": name, "tests": str(len(statuses)),
        "failures": str(statuses.count("failure")),
        "errors": str(statuses.count("error")),
        "skipped": str(statuses.count("skipped")),
    })
    for index, status in enumerate(statuses):
        case = ET.SubElement(root, "testcase", {"name": "case" + str(index), "classname": name})
        if status:
            ET.SubElement(case, status).text = "fixture"
    report = directory / ("TEST-" + name + ".xml")
    ET.ElementTree(root).write(report, encoding="unicode")
    return report


class ReportEvidenceTests(unittest.TestCase):
    def setUp(self):
        self.temporary = tempfile.TemporaryDirectory()
        self.root = pathlib.Path(self.temporary.name)

    def tearDown(self):
        self.temporary.cleanup()

    def test_no_xml_and_zero_executed_cases_are_rejected(self):
        with self.assertRaises(ReportValidationError):
            successful_reports([])
        with self.assertRaises(ReportValidationError):
            successful_reports([write_report(self.root, ())])

    def test_failure_error_skip_and_flaky_attempt_are_rejected(self):
        for status in ("failure", "error", "skipped", "flakyFailure", "flakyError"):
            with self.subTest(status=status), self.assertRaises(ReportValidationError):
                successful_reports([write_report(self.root, (None, status))])

    def test_report_counters_cannot_claim_cases_that_did_not_execute(self):
        report = write_report(self.root, ())
        tree = ET.parse(report)
        tree.getroot().set("tests", "2")
        tree.write(report)
        with self.assertRaises(ReportValidationError):
            successful_reports([report], expected_tests=2)

    def test_missing_counters_or_malformed_xml_are_rejected(self):
        report = self.root / "TEST-broken.xml"
        for xml in ("<testsuite", '<testsuite name="broken"><testcase/></testsuite>'):
            report.write_text(xml)
            with self.subTest(xml=xml), self.assertRaises(ReportValidationError):
                successful_reports([report])

    def test_exact_consumer_count_and_cross_language_exclusion(self):
        with self.assertRaises(ReportValidationError):
            successful_reports([write_report(self.root, (None,))], expected_tests=2)
        report = write_report(self.root, name="example.CrossLanguageStoresTest")
        with self.assertRaises(ReportValidationError):
            successful_reports([report], excluded_suites=("CrossLanguageStoresTest",))
        counts, _ = successful_reports([write_report(self.root)], expected_tests=2)
        self.assertEqual(dict(tests=2, failures=0, errors=0, skipped=0), counts)


class RunnerIntegrationTests(unittest.TestCase):
    def setUp(self):
        self.temporary = tempfile.TemporaryDirectory()
        self.root = pathlib.Path(self.temporary.name)
        self.write_pom("0.5.0")
        self.env = self.root / "env.json"
        self.env.write_text(json.dumps({
            "PIPELOGIQ_TEST_API_URL": "http://127.0.0.1:8081",
            "PIPELOGIQ_TEST_API_KEY": "fixture",
            "PIPELOGIQ_TEST_DATABASE_URL": "postgresql://fixture:fixture@127.0.0.1:5432/test",
            "PIPELOGIQ_TEST_RABBITMQ_URL": "amqp://127.0.0.1/",
            "PIPELOGIQ_TEST_REDIS": "127.0.0.1:6379",
        }))

    def tearDown(self):
        self.temporary.cleanup()

    def write_pom(self, version):
        # Parent/dependency versions deliberately differ from the SDK project version.
        modules = ["sdk-" + module for module in PACKAGES.SDK_MODULES] + ["examples", "integration-tests"]
        reactor = "".join("<module>" + module + "</module>" for module in modules)
        (self.root / "pom.xml").write_text(f'''<project xmlns="http://maven.apache.org/POM/4.0.0">
          <modelVersion>4.0.0</modelVersion>
          <parent><groupId>fixture</groupId><artifactId>parent</artifactId><version>1.2.3</version></parent>
          <groupId>com.pipelogiq</groupId><artifactId>pipelogiq-sdk-parent</artifactId><version>{version}</version>
          <modules>{reactor}</modules>
          <dependencies><dependency><groupId>fixture</groupId><artifactId>dependency</artifactId><version>4.5.6</version></dependency></dependencies>
        </project>''')
        for module in modules:
            directory = self.root / module
            directory.mkdir(exist_ok=True)
            artifact = PACKAGES.artifact_id(module.removeprefix("sdk-"))
            (directory / "pom.xml").write_text(f'''<project xmlns="http://maven.apache.org/POM/4.0.0">
              <parent><groupId>com.pipelogiq</groupId><artifactId>pipelogiq-sdk-parent</artifactId><version>{version}</version></parent>
              <artifactId>{artifact}</artifactId>
              <dependencies><dependency><groupId>com.pipelogiq</groupId><artifactId>pipelogiq-sdk-core</artifactId><version>${{project.version}}</version></dependency></dependencies>
            </project>''')
        core = self.root / "sdk-core/src/main/java/io/pipelogiq/sdk/core"
        (core / "execution").mkdir(parents=True, exist_ok=True)
        (core / "PipelogiqOptions.java").write_text('workerVersion = "' + version + '";')
        (core / "execution/AbstractWorkerRunner.java").write_text('.put("sdkVersion", "' + version + '")')

    def install_fixture_packages(self, version):
        for module in (*PACKAGES.SDK_MODULES, "parent"):
            artifact = PACKAGES.artifact_id(module)
            base = self.root / "artifacts/maven-repository/com/pipelogiq" / artifact / version
            base.mkdir(parents=True, exist_ok=True)
            stem = artifact + "-" + version
            source = self.root / "pom.xml" if module == "parent" else self.root / ("sdk-" + module) / "pom.xml"
            pom = source.read_bytes()
            (base / (stem + ".pom")).write_bytes(pom)
            if module == "parent":
                continue
            with zipfile.ZipFile(base / (stem + ".jar"), "w") as archive:
                metadata = "META-INF/maven/com.pipelogiq/" + artifact + "/"
                archive.writestr(metadata + "pom.xml", pom)
                archive.writestr(metadata + "pom.properties", f"groupId=com.pipelogiq\nartifactId={artifact}\nversion={version}\n")
            with zipfile.ZipFile(base / (stem + "-sources.jar"), "w") as archive:
                archive.writestr("Fixture.java", "class Fixture {}")

    def write_consumer_report(self, command, statuses=None):
        consumer = pathlib.Path(command[command.index("-f") + 1]).parent
        expected = 3 if consumer.name == "package-consumer" else 2
        return write_report(consumer / "target/surefire-reports", (None,) * expected if statuses is None else statuses)

    def test_nonexistent_selected_test_cannot_reuse_unselected_module_reports(self):
        stale = write_report(self.root / "sdk-core/target/surefire-reports")

        def no_tests(command, **kwargs):
            self.assertFalse(stale.exists(), "Unselected reports must be cleared before Maven")
            self.assertIn("-Dtest=Nonexistent", command)
            return subprocess.CompletedProcess(command, 0)

        with patch.object(LAB.subprocess, "run", side_effect=no_tests), contextlib.redirect_stdout(io.StringIO()):
            with self.assertRaisesRegex(SystemExit, "No fresh executed"):
                LAB.main(["--env", str(self.env), "--module", "sdk-agent", "--test", "Nonexistent"], root=self.root)
        self.assertFalse(list(self.root.glob("artifacts/lab-*/summary.json")))

    def test_repeat_cannot_reuse_previous_attempts_reports(self):
        attempts = 0

        def first_only(command, **kwargs):
            nonlocal attempts
            attempts += 1
            if attempts == 1:
                write_report(self.root / "sdk-agent/target/surefire-reports")
            return subprocess.CompletedProcess(command, 0)

        with patch.object(LAB.subprocess, "run", side_effect=first_only), contextlib.redirect_stdout(io.StringIO()):
            with self.assertRaisesRegex(SystemExit, "No fresh executed"):
                LAB.main(["--env", str(self.env), "--repeat", "2"], root=self.root)
        summary = json.loads(next(self.root.glob("artifacts/lab-*/summary.json")).read_text())
        self.assertEqual(1, len(summary))
        self.assertEqual(2, attempts)

    def test_fresh_selected_suite_is_counted_without_stale_suites(self):
        write_report(self.root / "sdk-core/target/surefire-reports", (None,) * 10)

        def fresh(command, **kwargs):
            write_report(self.root / "sdk-agent/target/surefire-reports", (None,) * 3)
            return subprocess.CompletedProcess(command, 0)

        with patch.object(LAB.subprocess, "run", side_effect=fresh), contextlib.redirect_stdout(io.StringIO()):
            LAB.main(["--env", str(self.env), "--module", "sdk-agent"], root=self.root)
        summary = json.loads(next(self.root.glob("artifacts/lab-*/summary.json")).read_text())
        self.assertEqual(3, summary[0]["tests"])

    def test_consumer_zero_test_success_exit_cannot_reuse_reports_or_pass_manifest(self):
        stale = write_report(self.root / "artifacts/package-consumer/target/surefire-reports")
        manifest = self.root / "artifacts/package-verification.json"
        manifest.write_text('{"consumerTests":2,"old":true}')

        def no_tests(command, **kwargs):
            if "test" in command:
                self.assertIn("clean", command)
                self.assertFalse(stale.exists())
            return subprocess.CompletedProcess(command, 0)

        with patch.object(PACKAGES.subprocess, "run", side_effect=no_tests), contextlib.redirect_stdout(io.StringIO()):
            with self.assertRaisesRegex(SystemExit, "No fresh executed"):
                PACKAGES.main(root=self.root)
        self.assertFalse(manifest.exists())

    def test_consumer_wrong_count_and_failed_or_skipped_cases_never_publish_pass(self):
        for statuses in ((None,), (None, None), (None, None, "failure"), (None, None, "error"), (None, None, "skipped")):
            def report(command, **kwargs):
                if "test" in command:
                    self.write_consumer_report(command, statuses)
                return subprocess.CompletedProcess(command, 0)

            with self.subTest(statuses=statuses), patch.object(PACKAGES.subprocess, "run", side_effect=report), contextlib.redirect_stdout(io.StringIO()):
                with self.assertRaises(SystemExit):
                    PACKAGES.main(root=self.root)
                self.assertFalse((self.root / "artifacts/package-verification.json").exists())

    def test_successful_consumer_uses_parent_pom_version_and_parsed_fresh_evidence(self):
        version = "9.8.7"
        self.write_pom(version)

        def run(command, **kwargs):
            if "test" in command:
                self.assertIn("clean", command)
                directory = pathlib.Path(command[command.index("-f") + 1]).parent
                consumer = ET.parse(directory / "pom.xml").getroot()
                namespace = {"pom": "http://maven.apache.org/POM/4.0.0"}
                sdk_artifacts = [
                    (dependency.findtext("pom:artifactId", namespaces=namespace), dependency.findtext("pom:version", namespaces=namespace))
                    for dependency in consumer.findall("pom:dependencies/pom:dependency", namespace)
                    if dependency.findtext("pom:groupId", namespaces=namespace) == "com.pipelogiq"
                ]
                expected_artifacts = [PACKAGES.artifact_id(module) for module in PACKAGES.SDK_MODULES] if directory.name == "package-consumer" else ["pipelogiq-sdk"]
                self.assertEqual([(artifact, version) for artifact in expected_artifacts], sdk_artifacts)
                self.assertNotIn("io.pipelogiq", (directory / "pom.xml").read_text())
                if directory.name == "package-consumer":
                    source = (directory / "src/test/java/PackageConsumerTest.java").read_text()
                    self.assertIn("import io.pipelogiq.sdk.core.PipelogiqOptions;", source)
                    self.assertIn("io.pipelogiq.sdk.observability.OpenTelemetryAdapter.class", source)
                    self.assertIn("io.pipelogiq.sdk.spring.PipelogiqProperties.class", source)
                else:
                    source = (directory / "src/test/java/FacadeConsumerTest.java").read_text()
                    self.assertIn("Pipelogiq.worker().config(config).stages(", source)
                    self.assertIn("Pipelogiq.connect(config)", source)
                    self.assertNotIn("PipelogiqApiClient", source)
                    self.assertNotIn("systemPath", (directory / "pom.xml").read_text())
                self.assertNotIn("com.pipelogiq.sdk", source)
                self.write_consumer_report(command)
            else:
                self.install_fixture_packages(version)
            return subprocess.CompletedProcess(command, 0)

        with patch.object(PACKAGES.subprocess, "run", side_effect=run), contextlib.redirect_stdout(io.StringIO()):
            PACKAGES.main(root=self.root)
        result = json.loads((self.root / "artifacts/package-verification.json").read_text())
        self.assertEqual(version, result["version"])
        self.assertEqual(5, result["consumerTests"])
        self.assertEqual(dict(tests=5, failures=0, errors=0, skipped=0), result["consumerResults"])
        self.assertEqual(2, len(result["consumerReports"]))
        self.assertEqual(len(PACKAGES.SDK_MODULES), len(result["packages"]))
        self.assertEqual([3, 2], [consumer["results"]["tests"] for consumer in result["consumers"]])
        self.assertTrue(all(package["jar"].startswith("artifacts/maven-repository/com/pipelogiq/") for package in result["packages"]))

    def test_minimal_consumer_must_execute_fresh_tests_independently(self):
        directory = self.root / "artifacts/package-facade-consumer/target/surefire-reports"
        for statuses in (None, (None,), (None, "failure"), (None, "skipped")):
            stale = write_report(directory)

            def run(command, **kwargs):
                if "test" not in command:
                    self.install_fixture_packages("0.5.0")
                elif "package-facade-consumer" in str(command):
                    self.assertFalse(stale.exists(), "Minimal consumer must not reuse stale reports")
                    if statuses is not None:
                        self.write_consumer_report(command, statuses)
                else:
                    self.write_consumer_report(command)
                return subprocess.CompletedProcess(command, 0)

            with self.subTest(statuses=statuses), patch.object(PACKAGES.subprocess, "run", side_effect=run):
                with self.assertRaisesRegex(SystemExit, "package-facade-consumer"):
                    PACKAGES.main(root=self.root)
                self.assertFalse((self.root / "artifacts/package-verification.json").exists())

    def test_missing_or_unresolved_sdk_version_is_rejected_before_maven(self):
        for case, error in (("", "concrete SDK version"), ("${revision}", "concrete SDK version"),
                            ("0.5.0-preview.1", "stable SDK release"), ("0.5.0-SNAPSHOT", "stable SDK release"),
                            ("malformed-pom", "Cannot read SDK version"), ("missing-pom", "Cannot read SDK version")):
            self.write_pom(case)
            if case == "malformed-pom":
                (self.root / "pom.xml").write_text("<project>")
            elif case == "missing-pom":
                (self.root / "pom.xml").unlink()
            manifest = self.root / "artifacts/package-verification.json"
            manifest.parent.mkdir(parents=True, exist_ok=True)
            manifest.write_text(json.dumps({"version": "old", "consumerTests": 2}))
            with self.subTest(case=case), patch.object(PACKAGES.subprocess, "run") as run:
                with self.assertRaisesRegex(SystemExit, error):
                    PACKAGES.main(root=self.root)
                run.assert_not_called()
                self.assertFalse(manifest.exists())

    def test_reactor_dependency_and_runtime_version_drift_fail_before_maven(self):
        changes = (
            ("examples/pom.xml", "<version>0.5.0</version>", "<version>0.4.0</version>"),
            ("sdk-http/pom.xml", "${project.version}", "0.4.0"),
            ("sdk-core/src/main/java/io/pipelogiq/sdk/core/PipelogiqOptions.java", "0.5.0", "0.4.0"),
            ("sdk-core/src/main/java/io/pipelogiq/sdk/core/execution/AbstractWorkerRunner.java", "0.5.0", "0.4.0"),
            ("pom.xml", "<module>sdk-testing</module>", ""),
        )
        for relative_path, before, after in changes:
            self.write_pom("0.5.0")
            path = self.root / relative_path
            path.write_text(path.read_text().replace(before, after))
            with self.subTest(path=relative_path), patch.object(PACKAGES.subprocess, "run") as run:
                with self.assertRaises(SystemExit):
                    PACKAGES.main(root=self.root)
                run.assert_not_called()
                self.assertFalse((self.root / "artifacts/package-verification.json").exists())

    def test_installed_or_embedded_version_drift_cannot_produce_pass_manifest(self):
        for corruption in ("installed-pom", "embedded-pom", "embedded-properties"):
            def run(command, **kwargs):
                if "test" in command:
                    self.write_consumer_report(command)
                else:
                    self.install_fixture_packages("0.5.0")
                    base = self.root / "artifacts/maven-repository/com/pipelogiq/pipelogiq-sdk-core/0.5.0"
                    pom = base / "pipelogiq-sdk-core-0.5.0.pom"
                    if corruption == "installed-pom":
                        pom.write_text(pom.read_text().replace("0.5.0", "0.4.0"))
                    else:
                        metadata = "META-INF/maven/com.pipelogiq/pipelogiq-sdk-core/"
                        with zipfile.ZipFile(base / "pipelogiq-sdk-core-0.5.0.jar", "w") as archive:
                            content = pom.read_text()
                            archive.writestr(metadata + "pom.xml", content.replace("0.5.0", "0.4.0") if corruption == "embedded-pom" else content)
                            archive.writestr(metadata + "pom.properties", "groupId=com.pipelogiq\nartifactId=pipelogiq-sdk-core\nversion=0.4.0\n")
                return subprocess.CompletedProcess(command, 0)

            with self.subTest(corruption=corruption), patch.object(PACKAGES.subprocess, "run", side_effect=run):
                with self.assertRaisesRegex(SystemExit, "drift"):
                    PACKAGES.main(root=self.root)
                self.assertFalse((self.root / "artifacts/package-verification.json").exists())

    def test_legacy_or_mixed_sdk_dependencies_fail_before_maven(self):
        for relative_path in ("pom.xml", "sdk-http/pom.xml"):
            for group in ("io.pipelogiq", "com.unrelated"):
                self.write_pom("0.5.0")
                path = self.root / relative_path
                tree = ET.parse(path)
                dependency = tree.getroot().find(".//pom:dependency", PACKAGES.NS)
                dependency.find("pom:groupId", PACKAGES.NS).text = group
                dependency.find("pom:artifactId", PACKAGES.NS).text = "pipelogiq-sdk-core"
                dependency.find("pom:version", PACKAGES.NS).text = "${project.version}"
                tree.write(path, encoding="unicode")
                with self.subTest(path=relative_path, group=group), patch.object(PACKAGES.subprocess, "run") as run:
                    with self.assertRaisesRegex(SystemExit, "dependency coordinates drift"):
                        PACKAGES.main(root=self.root)
                    run.assert_not_called()
                    self.assertFalse((self.root / "artifacts/package-verification.json").exists())

    def test_installed_or_embedded_legacy_coordinates_cannot_produce_pass_manifest(self):
        cases = ("installed-group", "installed-parent", "installed-dependency", "embedded-dependency",
                 "embedded-properties", "legacy-metadata", "mixed-metadata")
        for corruption in cases:
            def run(command, **kwargs):
                if "test" in command:
                    self.write_consumer_report(command)
                else:
                    self.install_fixture_packages("0.5.0")
                    base = self.root / "artifacts/maven-repository/com/pipelogiq/pipelogiq-sdk-core/0.5.0"
                    pom = base / "pipelogiq-sdk-core-0.5.0.pom"
                    content = pom.read_text()
                    legacy_dependency = content.replace("<dependency><groupId>com.pipelogiq</groupId>", "<dependency><groupId>io.pipelogiq</groupId>")
                    if corruption == "installed-group":
                        pom.write_text(content.replace("com.pipelogiq", "io.pipelogiq"))
                    elif corruption == "installed-parent":
                        content = content.replace("<parent><groupId>com.pipelogiq</groupId>", "<parent><groupId>io.pipelogiq</groupId>")
                        pom.write_text(content.replace("</parent>", "</parent><groupId>com.pipelogiq</groupId>"))
                    elif corruption == "installed-dependency":
                        pom.write_text(legacy_dependency)
                    else:
                        metadata = "META-INF/maven/com.pipelogiq/pipelogiq-sdk-core/"
                        legacy = "META-INF/maven/io.pipelogiq/pipelogiq-sdk-core/"
                        with zipfile.ZipFile(base / "pipelogiq-sdk-core-0.5.0.jar", "w") as archive:
                            prefix = legacy if corruption == "legacy-metadata" else metadata
                            archive.writestr(prefix + "pom.xml", legacy_dependency if corruption == "embedded-dependency" else content)
                            group = "io.pipelogiq" if corruption == "embedded-properties" else "com.pipelogiq"
                            archive.writestr(prefix + "pom.properties", f"groupId={group}\nartifactId=pipelogiq-sdk-core\nversion=0.5.0\n")
                            if corruption == "mixed-metadata":
                                archive.writestr(legacy + "pom.xml", content)
                return subprocess.CompletedProcess(command, 0)

            with self.subTest(corruption=corruption), patch.object(PACKAGES.subprocess, "run", side_effect=run):
                with self.assertRaisesRegex(SystemExit, "drift"):
                    PACKAGES.main(root=self.root)
                self.assertFalse((self.root / "artifacts/package-verification.json").exists())


if __name__ == "__main__":
    unittest.main()
