#!/usr/bin/env python3
"""Install only into an isolated local repository and test a consumer without reactor/project references."""
import hashlib
import json
import os
import pathlib
import subprocess
import textwrap
import xml.etree.ElementTree as ET
import zipfile
from verification_reports import clear_reports, successful_reports, ReportValidationError
from release_versions import SDK_MODULES, NS, verify_release_versions

ROOT = pathlib.Path(__file__).resolve().parents[1]


def verify_packaged_pom(data, artifact, version):
    """Reject mismatched artifact metadata, including inherited and internal versions."""
    try:
        pom = ET.fromstring(data)
    except ET.ParseError as error:
        raise SystemExit("Invalid packaged POM for " + artifact) from error
    group = pom.findtext("pom:groupId", None, NS) or pom.findtext("pom:parent/pom:groupId", "", NS)
    actual_version = pom.findtext("pom:version", None, NS) or pom.findtext("pom:parent/pom:version", "", NS)
    if (group, pom.findtext("pom:artifactId", "", NS), actual_version) != ("io.pipelogiq", artifact, version):
        raise SystemExit("Packaged SDK coordinates/version drift for " + artifact)
    parent = pom.find("pom:parent", NS)
    if parent is not None and parent.findtext("pom:groupId", "", NS) == "io.pipelogiq":
        if parent.findtext("pom:version", "", NS) != version:
            raise SystemExit("Packaged SDK parent version drift for " + artifact)
    for dependency in pom.findall(".//pom:dependency", NS):
        if dependency.findtext("pom:groupId", "", NS) == "io.pipelogiq":
            if dependency.findtext("pom:version", "", NS) not in (version, "${project.version}"):
                raise SystemExit("Packaged SDK dependency version drift for " + artifact)


def main(root=ROOT):
    ROOT = pathlib.Path(root)
    ARTIFACTS = ROOT / "artifacts"
    REPO = ARTIFACTS / "maven-repository"
    CONSUMER = ARTIFACTS / "package-consumer"
    MODULES = SDK_MODULES
    CONSUMER.mkdir(parents=True, exist_ok=True)
    manifest = ARTIFACTS / "package-verification.json"
    manifest.unlink(missing_ok=True)
    VERSION = verify_release_versions(ROOT)
    log_path = ARTIFACTS / "package-verification.log"
    with log_path.open("w") as log:
        def run(arguments, cwd=ROOT):
            completed = subprocess.run([str(ROOT / "mvnw"), "-B", "-Dmaven.repo.local=" + str(REPO), *arguments], cwd=cwd, stdout=log, stderr=subprocess.STDOUT)
            log.flush()
            if completed.returncode:
                raise SystemExit("Package verification failed; see " + str(log_path))
        run(["clean", "install", "-DskipTests", "-pl", "sdk-http,sdk-amqp,sdk-redis,sdk-postgres,sdk-testing", "-am"])
        dependencies = "".join(f"<dependency><groupId>io.pipelogiq</groupId><artifactId>pipelogiq-sdk-{module}</artifactId><version>{VERSION}</version></dependency>" for module in MODULES)
        (CONSUMER / "pom.xml").write_text(f'''<project xmlns="http://maven.apache.org/POM/4.0.0"><modelVersion>4.0.0</modelVersion>
          <groupId>local.validation</groupId><artifactId>independent-java-consumer</artifactId><version>1</version>
          <properties><maven.compiler.release>17</maven.compiler.release><project.build.sourceEncoding>UTF-8</project.build.sourceEncoding></properties>
          <dependencies>{dependencies}<dependency><groupId>org.junit.jupiter</groupId><artifactId>junit-jupiter</artifactId><version>5.14.4</version><scope>test</scope></dependency></dependencies>
          <build><plugins><plugin><groupId>org.apache.maven.plugins</groupId><artifactId>maven-compiler-plugin</artifactId><version>3.16.0</version></plugin>
          <plugin><groupId>org.apache.maven.plugins</groupId><artifactId>maven-surefire-plugin</artifactId><version>3.6.0</version><configuration><systemPropertyVariables><expectedRepository>{REPO}</expectedRepository></systemPropertyVariables></configuration></plugin></plugins></build>
        </project>''')
        source = CONSUMER / "src/test/java/PackageConsumerTest.java"
        source.parent.mkdir(parents=True, exist_ok=True)
        source.write_text(textwrap.dedent('''
            import org.junit.jupiter.api.Test;
            import static org.junit.jupiter.api.Assertions.*;
            import io.pipelogiq.sdk.core.PipelogiqOptions;
            import io.pipelogiq.sdk.core.builders.PipelineBuilder;
            import io.pipelogiq.sdk.testing.AgentTestHarness;
            import java.nio.file.Path;
            import java.util.Map;
            class PackageConsumerTest {
              @Test void allSevenArtifactsComeFromJarsInIsolatedRepository() throws Exception {
                for (Class<?> type : new Class<?>[]{PipelogiqOptions.class,
                    io.pipelogiq.sdk.http.HttpPipelineRunner.class, io.pipelogiq.sdk.amqp.AmqpPipelineRunner.class,
                    io.pipelogiq.sdk.agent.AgentRuntime.class, io.pipelogiq.sdk.redis.RedisAgentSessionStore.class,
                    io.pipelogiq.sdk.postgres.PostgresAgentSessionStore.class, AgentTestHarness.class}) {
                  Path location=Path.of(type.getProtectionDomain().getCodeSource().getLocation().toURI());
                  assertTrue(location.startsWith(Path.of(System.getProperty("expectedRepository"))));
                  assertTrue(location.toString().endsWith(".jar"));
                  try(var bytes=type.getResourceAsStream("/"+type.getName().replace('.','/')+".class")) {
                    byte[] header=bytes.readNBytes(8); assertEquals(61,((header[6]&255)<<8)|(header[7]&255));
                  }
                }
              }
              @Test void consumerCanBuildPipelineAndExecutePackagedProductionAgentHandlers() {
                var options=PipelogiqOptions.builder().apiKey("fixture").build();
                try(var pipeline=PipelineBuilder.create("consumer",options).withAction("stage","Handler",Map.of("value",1))) {
                  assertEquals("Handler",pipeline.build().path("stages").get(0).path("stageHandlerName").asText());
                }
                var result=AgentTestHarness.create().withScenario(s->s.thenFinishWith("Packaged SDK works")).run("Run locally");
                assertTrue(result.isSuccess()); assertEquals("Packaged SDK works",result.finalResponse());
              }
            }
        '''))
        clear_reports([CONSUMER / "target/surefire-reports"])
        run(["-f", str(CONSUMER / "pom.xml"), "clean", "test"])
        try:
            consumer_counts, consumer_reports = successful_reports(
                (CONSUMER / "target/surefire-reports").glob("TEST-*.xml"), expected_tests=2
            )
        except ReportValidationError as error:
            raise SystemExit("Package verification failed: " + str(error)) from error
    evidence = []
    parent_pom = REPO / "io/pipelogiq/pipelogiq-sdk-parent" / VERSION / ("pipelogiq-sdk-parent-" + VERSION + ".pom")
    verify_packaged_pom(parent_pom.read_bytes(), "pipelogiq-sdk-parent", VERSION)
    for module in MODULES:
        base = REPO / "io/pipelogiq" / ("pipelogiq-sdk-" + module) / VERSION
        jar = base / ("pipelogiq-sdk-" + module + "-" + VERSION + ".jar")
        sources = base / (jar.stem + "-sources.jar")
        if not jar.is_file() or not sources.is_file():
            raise SystemExit("Missing binary/source artifact for " + module)
        artifact = "pipelogiq-sdk-" + module
        pom = base / (jar.stem + ".pom")
        verify_packaged_pom(pom.read_bytes(), artifact, VERSION)
        with zipfile.ZipFile(jar) as archive:
            metadata = "META-INF/maven/io.pipelogiq/" + artifact + "/"
            verify_packaged_pom(archive.read(metadata + "pom.xml"), artifact, VERSION)
            properties = dict(line.split("=", 1) for line in archive.read(metadata + "pom.properties").decode().splitlines() if "=" in line and not line.startswith("#"))
            if any(properties.get(key) != value for key, value in {"groupId": "io.pipelogiq", "artifactId": artifact, "version": VERSION}.items()):
                raise SystemExit("Embedded SDK properties drift for " + artifact)
        with zipfile.ZipFile(sources) as archive:
            if not any(name.endswith(".java") for name in archive.namelist()):
                raise SystemExit("Empty source artifact for " + module)
        evidence.append({"module": module, "jar": str(jar.relative_to(ROOT)), "sha256": hashlib.sha256(jar.read_bytes()).hexdigest(), "sources": str(sources.relative_to(ROOT)), "pom": str(pom.relative_to(ROOT))})
    manifest.write_text(json.dumps({"version": VERSION, "consumerTests": consumer_counts["tests"], "consumerResults": consumer_counts, "consumerReports": [str(report.relative_to(ROOT)) for report in consumer_reports], "packages": evidence}, indent=2) + "\n")
    print("Verified stable " + VERSION + ", 7 binary/source artifacts, 8 POMs, embedded versions and 2 independent consumer tests in the isolated local repository.")


if __name__ == "__main__":
    main()
