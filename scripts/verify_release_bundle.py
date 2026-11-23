"""Validate a local Central bundle; never upload or modify it."""
import argparse
import hashlib
import pathlib
import zipfile
import xml.etree.ElementTree as ET

from release_versions import artifact_id, ROOT, SDK_MODULES, SDK_GROUP, SDK_GROUP_PATH, NS, verify_release_versions, verify_sdk_dependencies


def verify_bundle(bundle, version, *, unsigned=False):
    expected = {}
    for module in (*SDK_MODULES, "parent"):
        artifact = artifact_id(module)
        stem = SDK_GROUP_PATH + "/" + artifact + "/" + version + "/" + artifact + "-" + version
        expected[stem + ".pom"] = artifact
        if module != "parent":
            expected.update({stem + suffix: artifact for suffix in (".jar", "-sources.jar", "-javadoc.jar")})
    with zipfile.ZipFile(bundle) as archive:
        files = [item.filename for item in archive.infolist() if not item.is_dir()]
        if len(files) != len(set(files)):
            raise SystemExit("Release bundle contains duplicate paths")
        allowed = set(expected)
        for name in expected:
            allowed.update(name + "." + suffix for suffix in ("md5", "sha1", "sha256", "sha512", "asc"))
        if set(files) - allowed or set(expected) - set(files):
            raise SystemExit("Release bundle has missing or unexpected SDK artifacts")
        for name, artifact in expected.items():
            data = archive.read(name)
            if not unsigned and name + ".asc" not in files:
                raise SystemExit("Release bundle is missing signatures")
            for algorithm in ("md5", "sha1", "sha256", "sha512"):
                checksum = name + "." + algorithm
                if checksum not in files or archive.read(checksum).decode().strip().lower() != hashlib.new(algorithm, data).hexdigest():
                    raise SystemExit("Release bundle checksum mismatch: " + name)
            if name.endswith(".pom"):
                pom = ET.fromstring(data)
                actual_version = pom.findtext("pom:version", None, NS) or pom.findtext("pom:parent/pom:version", "", NS)
                actual_group = pom.findtext("pom:groupId", None, NS) or pom.findtext("pom:parent/pom:groupId", "", NS)
                if actual_group != SDK_GROUP or pom.findtext("pom:artifactId", "", NS) != artifact or actual_version != version:
                    raise SystemExit("Release bundle POM coordinates do not match the release")
                if artifact != "pipelogiq-sdk-parent" and pom.find("pom:parent", NS) is not None:
                    parent = tuple(pom.findtext("pom:parent/pom:" + field, "", NS) for field in ("groupId", "artifactId", "version"))
                    if parent != (SDK_GROUP, "pipelogiq-sdk-parent", version):
                        raise SystemExit("Release bundle POM parent coordinates do not match the release")
                verify_sdk_dependencies(pom, version, "release bundle " + artifact)
                # Project name is not inherited; Central requires it on every module.
                if not pom.findtext("pom:name", "", NS).strip():
                    raise SystemExit("Release bundle POM is missing Central metadata: name (" + artifact + ")")
                # The remaining metadata can be inherited from the parent.
                if artifact == "pipelogiq-sdk-parent":
                    for path in ("url", "name", "description", "licenses/license/name", "developers/developer/name", "scm/url", "scm/connection", "scm/developerConnection", "scm/tag"):
                        if not pom.findtext("/".join("pom:" + part for part in path.split("/")), "", NS):
                            raise SystemExit("Parent POM is missing Central metadata: " + path)
    return len(expected)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("bundle", type=pathlib.Path)
    parser.add_argument("--unsigned", action="store_true", help="allow unsigned local previews; never suitable for upload")
    args = parser.parse_args()
    count = verify_bundle(args.bundle, verify_release_versions(ROOT), unsigned=args.unsigned)
    print(f"Verified {count} release artifacts and checksums" + (" (unsigned local preview)" if args.unsigned else "; signatures present"))


if __name__ == "__main__":
    main()
