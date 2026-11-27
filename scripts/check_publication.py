"""Read-only release tag, repository and Central environment checks."""
import argparse
import json
import os
import subprocess
import urllib.error
import urllib.request

from release_versions import ROOT, verify_release_versions

REPOSITORY = "pipelogiq/pipelogiq-sdk-java"
ENVIRONMENT = "maven-central"


def check_tag(root, tag):
    version = verify_release_versions(root)
    if tag != "v" + version:
        raise SystemExit("Release tag must exactly match v" + version)

    def git(*arguments):
        result = subprocess.run(["git", *arguments], cwd=root, capture_output=True, text=True)
        if result.returncode:
            raise SystemExit("Release Git check failed: " + " ".join(arguments))
        return result.stdout.strip()

    origin = git("remote", "get-url", "origin")
    if origin not in ("git@github.com:" + REPOSITORY + ".git", "https://github.com/" + REPOSITORY + ".git", "https://github.com/" + REPOSITORY):
        raise SystemExit("Release origin must be the canonical Java SDK repository")
    head = git("rev-parse", "--verify", "HEAD")
    if git("status", "--porcelain", "--untracked-files=all"):
        raise SystemExit("Release checkout must be clean, including untracked source files")
    if git("cat-file", "-t", "refs/tags/" + tag) != "tag":
        raise SystemExit("Release tag must be annotated")
    if git("rev-parse", "--verify", "refs/tags/" + tag + "^{commit}") != head:
        raise SystemExit("Release tag must identify the checked-out commit")
    git("merge-base", "--is-ancestor", head, "refs/remotes/origin/main")
    return version


def check_environment():
    if os.environ.get("GITHUB_REPOSITORY") != REPOSITORY:
        raise SystemExit("Publishing is only available from the canonical GitHub repository")
    token = os.environ.get("GITHUB_TOKEN", "")
    if not token:
        raise SystemExit("GITHUB_TOKEN is required to verify the publishing environment")
    request = urllib.request.Request(
        "https://api.github.com/repos/" + REPOSITORY + "/environments/" + ENVIRONMENT,
        headers={"Accept": "application/vnd.github+json", "Authorization": "Bearer " + token,
                 "X-GitHub-Api-Version": "2026-03-10"},
    )
    try:
        with urllib.request.urlopen(request, timeout=30) as response:
            environment = json.load(response)
    except (urllib.error.URLError, ValueError) as error:
        raise SystemExit("Cannot verify the protected maven-central environment; configure environment access first") from error
    rules = environment.get("protection_rules", [])
    reviews = [rule for rule in rules if rule.get("type") == "required_reviewers"]
    if not any(rule.get("reviewers") and rule.get("prevent_self_review") is True for rule in reviews):
        raise SystemExit("maven-central must require reviewers and prevent self-review before staging is enabled")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("tag", help="existing annotated release tag, for example v0.5.1")
    parser.add_argument("--github-environment", action="store_true")
    args = parser.parse_args()
    check_tag(ROOT, args.tag)
    if args.github_environment:
        check_environment()
    print("Release tag, commit and checkout verified" + ("; publishing environment protected" if args.github_environment else ""))


if __name__ == "__main__":
    main()
