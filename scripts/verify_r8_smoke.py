"""Fail closed on missing, crashed, skipped or incomplete R8 Release instrumentation."""
import argparse
from collections import Counter
from pathlib import Path
import xml.etree.ElementTree as ET

EXPECTED_CLASS = "com.kitsunescan.lab.R8ReleaseSmokeTest"
EXPECTED = {
    (EXPECTED_CLASS, "minifiedReleaseStartsAndRecreatesComposeWorkspace"),
    (EXPECTED_CLASS, "minifiedReleaseRestoresInputGridAcrossAllScales"),
}


def verify(directory: Path) -> None:
    reports = sorted(directory.rglob("TEST-*.xml"))
    if not reports:
        raise ValueError(f"No R8 Release XML reports in {directory}")
    for report in reports:
        root = ET.parse(report).getroot()
        if root.tag not in {"testsuites", "testsuite"}:
            raise ValueError(f"{report}: unexpected XML root {root.tag}")
        for suite in root.iter():
            if suite.tag not in {"testsuites", "testsuite"}:
                continue
            for attr in ("failures", "errors", "skipped"):
                if int(suite.get(attr, "0")):
                    raise ValueError(f"{report}: {attr}={suite.get(attr)}")
            if "tests" in suite.attrib and int(suite.attrib["tests"]) != len(list(suite.iter("testcase"))):
                raise ValueError(f"{report}: declared test count disagrees with actual testcases")
        counts = Counter()
        for case in root.iter("testcase"):
            if any(case.find(tag) is not None for tag in ("failure", "error", "skipped")):
                raise ValueError(f"{report}: unsuccessful testcase {case.get('name')}")
            counts[(case.get("classname"), case.get("name"))] += 1
        if counts != Counter(EXPECTED):
            raise ValueError(f"{report}: expected exactly {sorted(EXPECTED)}, got {dict(counts)}")
        print(f"{report}: all {len(EXPECTED)} expected R8 Release tests passed")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("report_dir", type=Path)
    args = parser.parse_args()
    try:
        verify(args.report_dir)
    except (OSError, ValueError, ET.ParseError) as exc:
        parser.exit(1, f"R8 Release verification failed: {exc}\n")
