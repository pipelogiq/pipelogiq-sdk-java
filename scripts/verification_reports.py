"""Fail-closed validation of fresh Maven Surefire evidence shared by local runners."""
import pathlib
import shutil
import xml.etree.ElementTree as ET


class ReportValidationError(ValueError):
    """Test execution did not produce complete, successful evidence."""


def clear_reports(directories):
    """Delete prior reports before invocation, including modules outside a selected reactor."""
    for directory in directories:
        directory = pathlib.Path(directory)
        if directory.is_symlink():
            directory.unlink()
        elif directory.exists():
            shutil.rmtree(directory)


def successful_reports(reports, *, expected_tests=None, excluded_suites=()):
    """Require new XML reports, actual test cases and zero failures/errors/skips.

    Call clear_reports before launching Maven. An exit code of zero alone is not
    proof of test execution: selectors can match no tests with Maven's opt-out.
    """
    counts = dict(tests=0, failures=0, errors=0, skipped=0)
    included = []
    for report in sorted(map(pathlib.Path, reports)):
        try:
            suite = ET.parse(report).getroot()
            if suite.tag != "testsuite":
                raise ReportValidationError("Expected a Surefire testsuite: " + str(report))
            if any(suite.attrib.get("name", "").endswith(name) for name in excluded_suites):
                continue
            numbers = {key: int(suite.attrib[key]) for key in counts}
            if any(value < 0 for value in numbers.values()):
                raise ReportValidationError("Negative Surefire count: " + str(report))
            cases = suite.findall("testcase")
            observed = dict(
                tests=len(cases),
                failures=sum(case.find("failure") is not None for case in cases),
                errors=sum(case.find("error") is not None for case in cases),
                skipped=sum(case.find("skipped") is not None for case in cases),
            )
            if numbers != observed:
                raise ReportValidationError("Surefire counts do not match test cases: " + str(report))
            # A successful rerun must not hide a flaky failing attempt either.
            if any(True for _ in suite.iter("flakyFailure")) or any(True for _ in suite.iter("flakyError")):
                raise ReportValidationError("Surefire contains a flaky failing attempt: " + str(report))
            for key in counts:
                counts[key] += numbers[key]
            included.append(report)
        except (ET.ParseError, KeyError, ValueError) as error:
            if isinstance(error, ReportValidationError):
                raise
            raise ReportValidationError("Invalid Surefire report: " + str(report)) from error
    if not included or counts["tests"] == 0:
        raise ReportValidationError("No fresh executed Surefire tests were reported")
    if any(counts[key] for key in ("failures", "errors", "skipped")):
        raise ReportValidationError("Verification requires zero failures/errors/skips: " + str(counts))
    if expected_tests is not None and counts["tests"] != expected_tests:
        raise ReportValidationError(
            f"Expected exactly {expected_tests} fresh tests, got {counts['tests']}"
        )
    return counts, included
