"""Regression checks for Java SDK module POM metadata and first-run documentation snippets."""
from pathlib import Path
import re
import unittest
import xml.etree.ElementTree as ET

from release_versions import NS, ROOT, SDK_MODULES, artifact_id, verify_release_versions


def code_blocks(text: str, lang: str) -> list[str]:
    return re.findall(rf"^```{re.escape(lang)}\s*\n(.*?)^```", text, re.M | re.S)


class DocsAndMetadataTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.version = verify_release_versions(ROOT)

    def test_parent_and_module_poms_have_distinct_names_descriptions_and_urls(self):
        parent = ET.parse(ROOT / "pom.xml").getroot()
        parent_name = (parent.findtext("pom:name", "", NS) or "").strip()
        parent_desc = (parent.findtext("pom:description", "", NS) or "").strip()
        self.assertIn("Parent POM", parent_name)
        self.assertIn("build metadata", parent_desc.lower())

        seen_names = {parent_name}
        seen_descs = {parent_desc}
        for module in SDK_MODULES:
            pom = ET.parse(ROOT / f"sdk-{module}/pom.xml").getroot()
            name = (pom.findtext("pom:name", "", NS) or "").strip()
            desc = (pom.findtext("pom:description", "", NS) or "").strip()
            url = (pom.findtext("pom:url", "", NS) or "").strip()
            with self.subTest(module=module):
                self.assertTrue(name and name not in seen_names, f"Duplicate or empty name in sdk-{module}")
                self.assertTrue(desc and desc not in seen_descs, f"Duplicate or empty description in sdk-{module}")
                self.assertEqual(
                    url,
                    f"https://github.com/pipelogiq/pipelogiq-sdk-java/tree/main/sdk-{module}",
                )
                seen_names.add(name)
                seen_descs.add(desc)

    def test_direct_transport_readmes_keep_workers_alive_and_register_both_order_stages(self):
        for transport, runner_cls in (("http", "HttpPipelineRunner"), ("amqp", "AmqpPipelineRunner")):
            text = (ROOT / f"sdk-{transport}/README.md").read_text()
            with self.subTest(transport=transport):
                dep_xml = code_blocks(text, "xml")[0]
                self.assertIn(f"<artifactId>{artifact_id(transport)}</artifactId>", dep_xml)
                self.assertIn(f"<version>{self.version}</version>", dep_xml)
                self.assertNotIn("<artifactId>pipelogiq-sdk</artifactId>", dep_xml)

                java = code_blocks(text, "java")[0]
                for expected in (
                    f"new {runner_cls}(options)",
                    "runner.registry().register(ValidateOrder.class);",
                    "runner.registry().register(RecordOrder.class);",
                    "Runtime.getRuntime().addShutdownHook(",
                    "runner.stop(",
                    "var lifetime = runner.start();",
                    "runner.awaitReady(",
                    "lifetime.get();",
                ):
                    self.assertIn(expected, java)
                self.assertNotRegex(text, r"v0\.5\.0\+|or later 0\.5\.x")

    def test_consumer_guide_matches_runtime_coordinates_and_examples(self):
        guide = (ROOT / "docs/getting-started.md").read_text()
        pom = ET.fromstring(code_blocks(guide, "xml")[0])
        dependency = pom.find("pom:dependencies/pom:dependency", NS)
        self.assertEqual(dependency.findtext("pom:groupId", "", NS), "com.pipelogiq")
        self.assertEqual(dependency.findtext("pom:artifactId", "", NS), artifact_id("runtime"))
        self.assertEqual(dependency.findtext("pom:version", "", NS), self.version)
        for main in ("OrdersApp", "SubmitOrder"):
            self.assertIn("class " + main, guide)
            self.assertIn("example." + main, guide)

    def test_root_readme_producer_matches_success_signal_and_documents_private_amqp(self):
        text = (ROOT / "README.md").read_text()
        producer = code_blocks(text, "java")[1]
        self.assertIn("waitForCompletion(created.id()", producer)
        self.assertIn("completed.status()", producer)
        self.assertIn('completed.context("recorded", Boolean.class)', producer)
        self.assertIn("SubmitOrder.java", text)
        self.assertIn("pipelogiq-app:8081", text)
        self.assertIn("make compose-latest-up", text)
        self.assertNotRegex(text, r"v0\.5\.0\+|or later 0\.5\.x")

        troubleshooting = (ROOT / "docs/troubleshooting.md").read_text()
        self.assertIn("make compose-latest-up", troubleshooting)
        self.assertIn("pipelogiq-app:8081", troubleshooting)


if __name__ == "__main__":
    unittest.main()
