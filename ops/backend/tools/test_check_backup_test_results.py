"""CI 누락 검사기가 실패·skip·보고서 누락을 실제로 거절하는지 검증한다."""

from pathlib import Path
import tempfile
import unittest
import xml.etree.ElementTree as ET

from importlib.util import module_from_spec, spec_from_file_location

spec = spec_from_file_location("checker", Path(__file__).with_name("check-backup-test-results.py"))
checker = module_from_spec(spec)
spec.loader.exec_module(checker)


class BackupResultsTest(unittest.TestCase):
    def setUp(self):
        self.temporary = tempfile.TemporaryDirectory()
        self.addCleanup(self.temporary.cleanup)
        self.directory = Path(self.temporary.name)
        for name, count in checker.REQUIRED.items():
            self.write(name, count)

    def write(self, name, count, outcome=None):
        root = ET.Element("testsuite", name=name, tests=str(count), skipped="0", failures="0", errors="0")
        for index in range(count):
            case = ET.SubElement(root, "testcase", name=f"case-{index}")
            if outcome and index == 0:
                ET.SubElement(case, outcome)
        ET.ElementTree(root).write(self.directory / f"TEST-{name}.xml")

    def test_all_required_tests_pass(self):
        self.assertEqual(checker.verify(self.directory), 15)

    def test_missing_report(self):
        next(self.directory.iterdir()).unlink()
        with self.assertRaises(ValueError):
            checker.verify(self.directory)

    def test_missing_cases(self):
        name, count = next(iter(checker.REQUIRED.items()))
        self.write(name, count - 1)
        with self.assertRaises(ValueError):
            checker.verify(self.directory)

    def test_skipped_and_failed_cases_are_rejected_even_with_zero_counters(self):
        name, count = next(iter(checker.REQUIRED.items()))
        for outcome in ("skipped", "failure", "error"):
            with self.subTest(outcome=outcome):
                self.write(name, count, outcome)
                with self.assertRaises(ValueError):
                    checker.verify(self.directory)


if __name__ == "__main__":
    unittest.main()
