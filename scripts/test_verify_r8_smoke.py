import tempfile
import unittest
from pathlib import Path
from xml.etree.ElementTree import Element, SubElement, ElementTree

from verify_r8_smoke import EXPECTED, verify


class R8SmokeReportTest(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.directory = Path(self.temp.name)

    def write(self, cases, *, failures=0, skipped=0, declared=None):
        root = Element("testsuites", tests=str(len(cases) if declared is None else declared),
                       failures=str(failures), errors="0", skipped=str(skipped))
        suite = SubElement(root, "testsuite")
        for cls, name, status in cases:
            case = SubElement(suite, "testcase", classname=cls, name=name)
            if status:
                SubElement(case, status).text = "Instrumentation run failed due to Process crashed."
        ElementTree(root).write(self.directory / "TEST-device.xml")

    def test_exact_expected_tests_pass(self):
        self.write([(c, n, None) for c, n in EXPECTED])
        verify(self.directory)

    def test_missing_report_fails(self):
        with self.assertRaises(ValueError):
            verify(self.directory)

    def test_crash_despite_zero_exit_code_fails(self):
        (self.directory / "test-result-exit-code.txt").write_text("0")
        self.write([("android-test", "testRunFailed", "failure")], failures=1)
        with self.assertRaises(ValueError):
            verify(self.directory)

    def test_missing_duplicate_unexpected_skipped_and_failed_cases(self):
        good = [(c, n, None) for c, n in EXPECTED]
        for cases in (good[:1], good + good[:1], good + [("other", "test", None)],
                      [(c, n, "skipped") for c, n, _ in good],
                      [(c, n, "failure") for c, n, _ in good]):
            with self.subTest(cases=cases):
                self.write(cases)
                with self.assertRaises(ValueError):
                    verify(self.directory)

    def test_incorrect_report_counters_fail(self):
        self.write([(c, n, None) for c, n in EXPECTED], declared=3)
        with self.assertRaises(ValueError):
            verify(self.directory)
