"""List failing tests as GitHub annotations.

Job logs are visible only to people signed in with access to this repository, while annotations
show on the run's Summary page (and through the check-runs API) to anyone who can see the run.
The deploy workflow runs this after the test step fails:

    python3 .github/scripts/failing_tests.py target/surefire-reports [maven log ...]

When no report exists, the end of the first Maven log given is shown instead.

It reads the Surefire XML reports and prints one ::error per failing test, with the assertion
message and the deepest "Caused by:" lines (where a failed Spring context or migration shows its
real reason), then one ::error naming every failing test. GitHub keeps at most 10 error
annotations per step, so the details stop at 9.
"""
import glob
import os
import sys
import xml.etree.ElementTree as ET

MAX_DETAILED = 9


def escape_data(text):
    return text.replace("%", "%25").replace("\r", "%0D").replace("\n", "%0A")


def escape_property(text):
    return escape_data(text).replace(":", "%3A").replace(",", "%2C")


def failures(report_dir):
    found = []
    for path in sorted(glob.glob(os.path.join(report_dir, "TEST-*.xml"))):
        try:
            root = ET.parse(path).getroot()
        except ET.ParseError:
            found.append((os.path.basename(path), "unreadable report"))
            continue
        for case in root.iter("testcase"):
            for kind in ("failure", "error"):
                element = case.find(kind)
                if element is None:
                    continue
                name = case.get("classname", "?").rsplit(".", 1)[-1] + "." + case.get("name", "?")
                message = (element.get("message") or element.get("type") or kind).strip()
                causes = [line.strip() for line in (element.text or "").splitlines()
                          if line.strip().startswith("Caused by:")]
                detail = "\n".join([message[:600]] + [cause[:400] for cause in causes[-2:]])
                found.append((name, detail))
    return found


def log_tail(paths, lines=25):
    """The last lines of the first Maven log that exists and has content, for a run with no reports."""
    for path in paths:
        try:
            with open(path, encoding="utf-8", errors="replace") as log:
                tail = [line.rstrip() for line in log.readlines()[-lines:]]
        except OSError:
            continue
        if any(tail):
            return path, "\n".join(tail)[-3000:]
    return None, ""


def main():
    report_dir = sys.argv[1] if len(sys.argv) > 1 else "target/surefire-reports"
    if not glob.glob(os.path.join(report_dir, "TEST-*.xml")):
        print(f"::error title=No test reports::No Surefire reports in {escape_data(report_dir)}: "
              "the build stopped before the tests ran (compilation or dependency resolution).")
        path, tail = log_tail(sys.argv[2:])
        if path:
            print(f"::error title={escape_property('End of ' + path)}::{escape_data(tail)}")
        return
    found = failures(report_dir)
    print(f"{len(found)} failing tests")
    for name, detail in found[:MAX_DETAILED]:
        print(f"::error title={escape_property(name)}::{escape_data(detail)}")
    if found:
        names = ", ".join(name for name, _ in found)
        print(f"::error title={escape_property(f'{len(found)} failing tests')}::{escape_data(names[:6000])}")


if __name__ == "__main__":
    main()
