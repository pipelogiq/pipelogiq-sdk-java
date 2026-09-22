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
from release_versions import artifact_id, SDK_MODULES, SDK_GROUP, SDK_GROUP_PATH, NS, verify_release_versions, verify_sdk_dependencies

ROOT = pathlib.Path(__file__).resolve().parents[1]


# This consumer intentionally has only pipelogiq-sdk plus test-scoped JUnit as direct dependencies.
FACADE_CONSUMER_SOURCE = r'''
    import org.junit.jupiter.api.Test;
    import org.junit.jupiter.api.io.TempDir;
    import static org.junit.jupiter.api.Assertions.*;
    import io.pipelogiq.sdk.Pipelogiq;
    import io.pipelogiq.sdk.PipelogiqConfig;
    import io.pipelogiq.sdk.core.execution.Stage;
    import io.pipelogiq.sdk.core.execution.StageHandler;
    import io.pipelogiq.sdk.core.execution.NoInputStageHandler;
    import io.pipelogiq.sdk.core.execution.StageContext;
    import io.pipelogiq.sdk.core.execution.StageResult;
    import java.nio.file.*;
    import java.util.Map;
    import java.net.InetSocketAddress;
    import java.nio.charset.StandardCharsets;
    import java.util.concurrent.atomic.AtomicReference;
    import com.sun.net.httpserver.HttpServer;

    public class FacadeConsumerTest {
      @TempDir Path temporary;
      public record Order(String id) {}
      @Stage("orders.validate.stable")
      public static final class RenamedValidate implements StageHandler<Order> {
        public StageResult execute(Order input, StageContext context) { return StageResult.success(input.id()); }
      }
      @Stage("orders.record")
      public static final class RecordOrder implements NoInputStageHandler {
        public StageResult execute(StageContext context) { return StageResult.success("recorded"); }
      }
      @Test void oneDependencyLoadsConfigAndBuildsHttpAndAmqpWorkers() throws Exception {
        for (String transport : new String[]{"http", "amqp"}) {
          Path file = temporary.resolve(transport + ".yaml");
          Files.writeString(file, "pipelogiq:\n  api-key: fixture\n  transport: " + transport + "\n");
          var config = PipelogiqConfig.load(file.toString(), Map.of());
          try (var worker = Pipelogiq.worker().config(config).stages(RenamedValidate.class, RecordOrder.class).build()) {
            assertEquals(2, worker.runner().registry().names().size());
            assertTrue(worker.runner().registry().names().contains("orders.validate.stable"));
            assertEquals(transport.equals("http") ? "HttpPipelineRunner" : "AmqpPipelineRunner", worker.runner().getClass().getSimpleName());
            assertFalse(worker.isRunning());
          }
        }
        Path jar = Path.of(Pipelogiq.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        assertTrue(jar.startsWith(Path.of(System.getProperty("expectedRepository"))));
        assertTrue(jar.getFileName().toString().startsWith("pipelogiq-sdk-"));
        assertTrue(jar.toString().endsWith(".jar"));
      }
      @Test void oneDependencySendsTypedPipelineToLocalFixture() throws Exception {
        var request = new AtomicReference<String>();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/pipelines", exchange -> {
          request.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
          byte[] response = "{\"id\":42,\"status\":\"Running\"}".getBytes(StandardCharsets.UTF_8);
          exchange.sendResponseHeaders(200, response.length);
          exchange.getResponseBody().write(response);
          exchange.close();
        });
        server.start();
        try {
          var config = PipelogiqConfig.from(Map.of("api-key", "fixture", "api-url", "http://127.0.0.1:" + server.getAddress().getPort()), Map.of());
          try (var client = Pipelogiq.connect(config)) {
            var response = client.pipeline("Packaged orders").stage(RenamedValidate.class, new Order("A")).stage(RecordOrder.class).send();
            assertEquals(42, response.id());
            assertFalse(response.isTerminal());
            assertTrue(request.get().contains("orders.validate.stable"));
            assertTrue(request.get().contains("orders.record"));
          }
        } finally { server.stop(0); }
      }
    }
'''


def verify_packaged_pom(data, artifact, version):
    """Reject mismatched artifact metadata, including inherited and internal versions."""
    try:
        pom = ET.fromstring(data)
    except ET.ParseError as error:
        raise SystemExit("Invalid packaged POM for " + artifact) from error
    group = pom.findtext("pom:groupId", None, NS) or pom.findtext("pom:parent/pom:groupId", "", NS)
    actual_version = pom.findtext("pom:version", None, NS) or pom.findtext("pom:parent/pom:version", "", NS)
    if (group, pom.findtext("pom:artifactId", "", NS), actual_version) != (SDK_GROUP, artifact, version):
        raise SystemExit("Packaged SDK coordinates/version drift for " + artifact)
    parent = pom.find("pom:parent", NS)
    if parent is not None and artifact != "pipelogiq-sdk-parent":
        inherited = tuple(parent.findtext("pom:" + field, "", NS) for field in ("groupId", "artifactId", "version"))
        if inherited != (SDK_GROUP, "pipelogiq-sdk-parent", version):
            raise SystemExit("Packaged SDK parent coordinates/version drift for " + artifact)
    verify_sdk_dependencies(pom, version, "packaged " + artifact)


def main(root=ROOT):
    ROOT = pathlib.Path(root)
    ARTIFACTS = ROOT / "artifacts"
    REPO = ARTIFACTS / "maven-repository"
    CONSUMER = ARTIFACTS / "package-consumer"
    FACADE_CONSUMER = ARTIFACTS / "package-facade-consumer"
    MODULES = SDK_MODULES
    CONSUMER.mkdir(parents=True, exist_ok=True)
    FACADE_CONSUMER.mkdir(parents=True, exist_ok=True)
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
        run(["clean", "install", "-DskipTests", "-pl", ",".join("sdk-" + module for module in SDK_MODULES), "-am"])
        dependencies = "".join(f"<dependency><groupId>{SDK_GROUP}</groupId><artifactId>{artifact_id(module)}</artifactId><version>{VERSION}</version></dependency>" for module in MODULES)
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
            public class PackageConsumerTest {
              @io.pipelogiq.sdk.core.execution.Stage("consumer.stable-name")
              public static final class RenamedStage implements io.pipelogiq.sdk.core.execution.StageHandler<Payload> {
                public io.pipelogiq.sdk.core.execution.StageResult execute(Payload input, io.pipelogiq.sdk.core.execution.StageContext context) {
                  return io.pipelogiq.sdk.core.execution.StageResult.success(input.message());
                }
              }
              public record Payload(String message) {}
              @Test void allArtifactsComeFromJarsInIsolatedRepository() throws Exception {
                for (Class<?> type : new Class<?>[]{PipelogiqOptions.class,
                    io.pipelogiq.sdk.http.HttpPipelineRunner.class, io.pipelogiq.sdk.amqp.AmqpPipelineRunner.class,
                    io.pipelogiq.sdk.agent.AgentRuntime.class, io.pipelogiq.sdk.redis.RedisAgentSessionStore.class,
                    io.pipelogiq.sdk.postgres.PostgresAgentSessionStore.class, AgentTestHarness.class,
                    io.pipelogiq.sdk.Pipelogiq.class, io.pipelogiq.sdk.spring.PipelogiqProperties.class,
                    io.pipelogiq.sdk.observability.OpenTelemetryAdapter.class}) {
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
              @Test void typedFacadeAndAnnotationRegistrationWorkFromPackagedCore() {
                try (var client = new io.pipelogiq.sdk.core.PipelogiqClient(PipelogiqOptions.builder().apiKey("fixture").build())) {
                  var definition = client.pipeline("typed-consumer").stage(RenamedStage.class, new Payload("hello")).definition();
                  assertEquals("consumer.stable-name", definition.stages().get(0).handlerName());
                  var registry = new io.pipelogiq.sdk.core.execution.HandlerRegistry();
                  registry.register(RenamedStage.class);
                  var dispatch = io.pipelogiq.sdk.core.Json.object().put("stageId", 1).put("pipelineId", 1)
                      .put("stageHandlerName", "consumer.stable-name").put("input", "{\\\"message\\\":\\\"hello\\\"}");
                  assertEquals("hello", registry.execute(dispatch).path("result").asText());
                }
              }
            }
        '''))
        facade_dependencies = f"<dependency><groupId>{SDK_GROUP}</groupId><artifactId>pipelogiq-sdk</artifactId><version>{VERSION}</version></dependency>"
        facade_pom = (CONSUMER / "pom.xml").read_text().replace(dependencies, facade_dependencies).replace(
            "independent-java-consumer", "independent-java-facade-consumer")
        (FACADE_CONSUMER / "pom.xml").write_text(facade_pom)
        facade_source = FACADE_CONSUMER / "src/test/java/FacadeConsumerTest.java"
        facade_source.parent.mkdir(parents=True, exist_ok=True)
        facade_source.write_text(textwrap.dedent(FACADE_CONSUMER_SOURCE))
        consumer_counts = dict(tests=0, failures=0, errors=0, skipped=0)
        consumer_reports = []
        consumers = []
        for consumer, expected in ((CONSUMER, 3), (FACADE_CONSUMER, 2)):
            clear_reports([consumer / "target/surefire-reports"])
            run(["-f", str(consumer / "pom.xml"), "clean", "test"])
            try:
                counts, reports = successful_reports(
                    (consumer / "target/surefire-reports").glob("TEST-*.xml"), expected_tests=expected
                )
            except ReportValidationError as error:
                raise SystemExit("Package verification failed (" + consumer.name + "): " + str(error)) from error
            for key in consumer_counts:
                consumer_counts[key] += counts[key]
            consumer_reports.extend(reports)
            consumers.append({"name": consumer.name, "results": counts,
                              "reports": [str(report.relative_to(ROOT)) for report in reports]})
    evidence = []
    parent_pom = REPO / SDK_GROUP_PATH / "pipelogiq-sdk-parent" / VERSION / ("pipelogiq-sdk-parent-" + VERSION + ".pom")
    verify_packaged_pom(parent_pom.read_bytes(), "pipelogiq-sdk-parent", VERSION)
    for module in MODULES:
        base = REPO / SDK_GROUP_PATH / (artifact_id(module)) / VERSION
        jar = base / (artifact_id(module) + "-" + VERSION + ".jar")
        sources = base / (jar.stem + "-sources.jar")
        if not jar.is_file() or not sources.is_file():
            raise SystemExit("Missing binary/source artifact for " + module)
        artifact = artifact_id(module)
        pom = base / (jar.stem + ".pom")
        verify_packaged_pom(pom.read_bytes(), artifact, VERSION)
        with zipfile.ZipFile(jar) as archive:
            metadata = "META-INF/maven/" + SDK_GROUP + "/" + artifact + "/"
            if any(name.startswith("META-INF/maven/io.pipelogiq/") for name in archive.namelist()):
                raise SystemExit("Embedded SDK legacy coordinates drift for " + artifact)
            if not {metadata + "pom.xml", metadata + "pom.properties"}.issubset(archive.namelist()):
                raise SystemExit("Missing embedded SDK metadata for " + artifact)
            verify_packaged_pom(archive.read(metadata + "pom.xml"), artifact, VERSION)
            properties = dict(line.split("=", 1) for line in archive.read(metadata + "pom.properties").decode().splitlines() if "=" in line and not line.startswith("#"))
            if any(properties.get(key) != value for key, value in {"groupId": SDK_GROUP, "artifactId": artifact, "version": VERSION}.items()):
                raise SystemExit("Embedded SDK properties drift for " + artifact)
        with zipfile.ZipFile(sources) as archive:
            if not any(name.endswith(".java") for name in archive.namelist()):
                raise SystemExit("Empty source artifact for " + module)
        evidence.append({"module": module, "jar": str(jar.relative_to(ROOT)), "sha256": hashlib.sha256(jar.read_bytes()).hexdigest(), "sources": str(sources.relative_to(ROOT)), "pom": str(pom.relative_to(ROOT))})
    manifest.write_text(json.dumps({"version": VERSION, "consumerTests": consumer_counts["tests"], "consumerResults": consumer_counts, "consumerReports": [str(report.relative_to(ROOT)) for report in consumer_reports], "consumers": consumers, "packages": evidence}, indent=2) + "\n")
    print("Verified stable " + VERSION + ", " + str(len(SDK_MODULES)) + " binary/source artifacts, " + str(len(SDK_MODULES) + 1) + " POMs, embedded versions and " + str(consumer_counts["tests"]) + " tests across two independent consumers in the isolated local repository.")


if __name__ == "__main__":
    main()
