#!/usr/bin/env python3
"""Run Java tests against an already running SDK Lab; never print credentials or launch paid providers."""
import argparse
import json
import os
import pathlib
import subprocess
import urllib.parse
import uuid
import shutil
from verification_reports import clear_reports, successful_reports, ReportValidationError

ROOT = pathlib.Path(__file__).resolve().parents[1]


def main(argv=None, root=ROOT):
    ROOT = pathlib.Path(root)
    parser = argparse.ArgumentParser()
    parser.add_argument("--env", type=pathlib.Path, default=ROOT.parent / "pipelogiq-sdk-lab/artifacts/env.json")
    parser.add_argument("--repeat", type=int, default=1)
    parser.add_argument("--module", default="")
    parser.add_argument("--test", default="")
    args = parser.parse_args(argv)
    if args.repeat < 1:
        parser.error("--repeat must be positive")
    config = json.loads(args.env.read_text())
    for key in ("PIPELOGIQ_TEST_API_URL", "PIPELOGIQ_TEST_DATABASE_URL", "PIPELOGIQ_TEST_RABBITMQ_URL", "PIPELOGIQ_TEST_REDIS"):
        address = config[key]
        parsed = urllib.parse.urlsplit(address if "://" in address else "redis://" + address)
        if parsed.hostname not in ("127.0.0.1", "localhost", "::1"):
            raise SystemExit("Lab tests require a loopback endpoint for " + key)
    env = os.environ.copy()
    env.update({k: v for k, v in config.items() if k.startswith("PIPELOGIQ_TEST_")})
    redis = config["PIPELOGIQ_TEST_REDIS"]
    env["PIPELOGIQ_JAVA_REDIS_URL"] = redis if "://" in redis else "redis://" + redis
    pg = urllib.parse.urlsplit(config["PIPELOGIQ_TEST_DATABASE_URL"])
    env["PIPELOGIQ_JAVA_POSTGRES_URL"] = "jdbc:postgresql://" + pg.hostname + ":" + str(pg.port or 5432) + pg.path
    env["PIPELOGIQ_JAVA_POSTGRES_USER"] = urllib.parse.unquote(pg.username or "")
    env["PIPELOGIQ_JAVA_POSTGRES_PASSWORD"] = urllib.parse.unquote(pg.password or "")
    run_directory = ROOT / "artifacts" / ("lab-" + uuid.uuid4().hex[:12])
    run_directory.mkdir(parents=True)
    summaries = []
    for attempt in range(1, args.repeat + 1):
        print(f"Java SDK Lab pass {attempt}/{args.repeat}", flush=True)
        cmd = [str(ROOT / "mvnw"), "-B", "clean", "test"]
        if args.module:
            cmd += ["-pl", args.module, "-am"]
        if args.test:
            cmd += ["-Dtest=" + args.test, "-Dsurefire.failIfNoSpecifiedTests=false"]
        else:
            # The two bidirectional exchange tests require a .NET write/read process;
            # their complete lifecycle runs separately through cross-language-stores.py.
            cmd += ["-Dtest=!CrossLanguageStoresTest", "-Dsurefire.failIfNoSpecifiedTests=false"]
        # A selected reactor only cleans its own modules. Clear all prior reports
        # before invoking Maven so unselected stale suites cannot satisfy this run.
        clear_reports(list(ROOT.glob("*/target/surefire-reports")))
        subprocess.run(cmd, cwd=ROOT, env=env, check=True)
        report_directory = run_directory / ("pass-" + str(attempt))
        report_directory.mkdir()
        try:
            counts, reports = successful_reports(
                ROOT.glob("*/target/surefire-reports/TEST-*.xml"),
                excluded_suites=("CrossLanguageStoresTest",),
            )
        except ReportValidationError as error:
            raise SystemExit("Lab verification failed: " + str(error)) from error
        for report in reports:
            shutil.copy2(report, report_directory / report.name)
        summaries.append(dict(attempt=attempt, **counts))
        (run_directory / "summary.json").write_text(json.dumps(summaries, indent=2) + "\n")
    print("Verified Lab reports: " + str(run_directory))


if __name__ == "__main__":
    main()
