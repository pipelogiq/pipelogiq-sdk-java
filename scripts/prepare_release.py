"""Build and inspect a local Central-format bundle without invoking Maven deploy."""
import argparse
import hashlib
from pathlib import Path
import subprocess
import zipfile

from release_versions import artifact_id, ROOT, SDK_MODULES, SDK_GROUP_PATH, verify_release_versions
from verify_release_bundle import verify_bundle


def prepare(root=ROOT, *, unsigned=False):
    root = Path(root)
    version = verify_release_versions(root)
    destination = root / "artifacts/release-preview" / version
    destination.mkdir(parents=True, exist_ok=True)
    bundle = destination / ("pipelogiq-sdk-" + version + ".zip")
    bundle.unlink(missing_ok=True)
    log = destination / "build.log"
    with log.open("w") as output:
        completed = subprocess.run([
            str(root / "mvnw"), "-B", "-Prelease", "-Dcentral.skipPublishing=true",
            "-Dgpg.skip=" + str(unsigned).lower(), "-DskipTests",
            "-pl", ",".join("sdk-" + module for module in SDK_MODULES), "-am", "clean", "verify",
        ], cwd=root, stdout=output, stderr=subprocess.STDOUT)
    if completed.returncode:
        raise SystemExit("Local release build failed; see " + str(log))
    try:
        with zipfile.ZipFile(bundle, "w", compression=zipfile.ZIP_DEFLATED) as archive:
            for module in (*SDK_MODULES, "parent"):
                artifact = artifact_id(module)
                stem = artifact + "-" + version
                directory = root if module == "parent" else root / ("sdk-" + module)
                entries = {stem + ".pom": directory / "pom.xml"}
                if module != "parent":
                    entries.update({stem + suffix: directory / "target" / (stem + suffix) for suffix in (".jar", "-sources.jar", "-javadoc.jar")})
                for name, source in entries.items():
                    path = SDK_GROUP_PATH + "/" + artifact + "/" + version + "/" + name
                    data = source.read_bytes()
                    archive.writestr(path, data)
                    for algorithm in ("md5", "sha1", "sha256", "sha512"):
                        archive.writestr(path + "." + algorithm, hashlib.new(algorithm, data).hexdigest())
                    if not unsigned:
                        signatures = list((directory / "target").rglob(name + ".asc"))
                        if len(signatures) != 1:
                            raise SystemExit("Expected one generated signature for " + name)
                        archive.writestr(path + ".asc", signatures[0].read_bytes())
        count = verify_bundle(bundle, version, unsigned=unsigned)
    except (OSError, ValueError, SystemExit):
        bundle.unlink(missing_ok=True)
        raise
    print(f"Prepared {count} local release artifacts: {bundle}")
    if unsigned:
        print("Unsigned preview only; no signing credentials used and nothing uploaded.")
    else:
        print("Signed local bundle only; nothing uploaded.")
    return bundle


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--unsigned", action="store_true", help="prepare a local preview without signing credentials")
    prepare(unsigned=parser.parse_args().unsigned)
