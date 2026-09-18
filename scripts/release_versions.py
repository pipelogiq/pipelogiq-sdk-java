"""Check stable SDK release versions without building or publishing anything."""
import pathlib
import re
import xml.etree.ElementTree as ET

ROOT = pathlib.Path(__file__).resolve().parents[1]
NS = {"pom": "http://maven.apache.org/POM/4.0.0"}
SDK_MODULES = ("core", "http", "amqp", "agent", "redis", "postgres", "testing")


def read_pom(path):
    try:
        return ET.parse(path).getroot()
    except (OSError, ET.ParseError) as error:
        raise SystemExit("Cannot read SDK version from " + str(path)) from error


def project_version(path):
    version = read_pom(path).findtext("pom:version", "", NS).strip()
    if not version or "${" in version:
        raise SystemExit("The parent POM must declare a concrete SDK version")
    if not re.fullmatch(r"(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)", version):
        raise SystemExit("A stable SDK release requires a major.minor.patch version: " + version)
    return version


def verify_release_versions(root=ROOT):
    root = pathlib.Path(root)
    version = project_version(root / "pom.xml")
    parent = read_pom(root / "pom.xml")
    modules = [module.text for module in parent.findall("pom:modules/pom:module", NS)]
    expected_modules = {"sdk-" + module for module in SDK_MODULES} | {"examples", "integration-tests"}
    if set(modules) != expected_modules or len(modules) != len(expected_modules):
        raise SystemExit("The release reactor must contain seven SDK libraries, examples and integration-tests")
    if (parent.findtext("pom:groupId", "", NS), parent.findtext("pom:artifactId", "", NS)) != ("io.pipelogiq", "pipelogiq-sdk-parent"):
        raise SystemExit("Unexpected SDK parent coordinates")
    for module in modules:
        pom = read_pom(root / module / "pom.xml")
        inherited = tuple(pom.findtext("pom:parent/pom:" + key, "", NS) for key in ("groupId", "artifactId", "version"))
        if inherited != ("io.pipelogiq", "pipelogiq-sdk-parent", version):
            raise SystemExit("SDK parent version/coordinates drift in " + module)
        expected_artifact = "pipelogiq-" + module if module.startswith("sdk-") else "pipelogiq-sdk-" + module
        if pom.findtext("pom:artifactId", "", NS) != expected_artifact:
            raise SystemExit("Unexpected SDK artifact in " + module)
        if pom.findtext("pom:version", version, NS) != version or pom.findtext("pom:groupId", "io.pipelogiq", NS) != "io.pipelogiq":
            raise SystemExit("SDK module version/coordinates drift in " + module)
        for dependency in pom.findall(".//pom:dependency", NS):
            if dependency.findtext("pom:groupId", "", NS) == "io.pipelogiq":
                if dependency.findtext("pom:version", "", NS) not in (version, "${project.version}"):
                    raise SystemExit("Internal SDK dependency version drift in " + module)
    runtime_versions = (
        ("sdk-core/src/main/java/io/pipelogiq/sdk/core/PipelogiqOptions.java", r'workerVersion\s*=\s*"([^"\n]+)"'),
        ("sdk-core/src/main/java/io/pipelogiq/sdk/core/execution/AbstractWorkerRunner.java", r'\.put\("sdkVersion",\s*"([^"\n]+)"\)'),
    )
    for relative_path, pattern in runtime_versions:
        try:
            matches = re.findall(pattern, (root / relative_path).read_text())
        except OSError as error:
            raise SystemExit("Cannot read SDK runtime version from " + relative_path) from error
        if matches != [version]:
            raise SystemExit("SDK runtime version drift in " + relative_path)
    return version


if __name__ == "__main__":
    print("Verified stable SDK " + verify_release_versions() + ": parent, 9 modules, internal dependencies and worker diagnostics.")
