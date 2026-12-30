"""Synthetic Android reports only. No ADB required."""
import runpy
import unittest
from pathlib import Path

api = runpy.run_path(str(Path(__file__).with_name("device-sample.py")))


class Diagnostics(unittest.TestCase):
    def test_window_counters_and_legacy(self):
        current = api["counters"]("Stats since: 778ns\nTotal frames rendered: 134\n"
                                  "Janky frames: 3 (2.24%)\nJanky frames (legacy): 5")
        self.assertEqual((14, 2), api["delta"]((778, 120, 1), current))
        for old in [None, (777, 100, 1), (778, 140, 3), (778, 134, 1)]:
            self.assertEqual((None, None), api["delta"](old, current))

    def test_missing_and_alternate_reports(self):
        self.assertIsNone(api["counters"]("Janky frames: 9"))
        self.assertIsNone(api["pss_kib"]("Permission denied"))
        self.assertEqual(32540, api["pss_kib"](" TOTAL PSS: 32540 TOTAL RSS: 79000"))
        self.assertEqual(4211, api["pss_kib"]("  TOTAL    4211  2718  1320"))


if __name__ == "__main__":
    unittest.main()
