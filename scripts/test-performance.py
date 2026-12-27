"""Synthetic CSV checks. Run with python3 scripts/test-performance.py."""
import runpy
import tempfile
import unittest
from pathlib import Path

report = runpy.run_path(str(Path(__file__).with_name("check-performance.py")))["report"]
header = "mode,camera,width,height,interval_ms,window_fps,analysis_fps,p95_ms,pss_mb,thermal\n"


class DiagnosticsTest(unittest.TestCase):
    def summarize(self, rows):
        with tempfile.TemporaryDirectory() as folder:
            path = Path(folder) / "metrics.csv"
            path.write_text(header + rows, encoding="utf-8")
            return report(path)

    def test_weighted_and_missing(self):
        data = self.summarize("FRAME,back,480,640,2000,50,12,120,230,1\n"
                              "POSE,front,480,640,4000,35,6,,300,3\n")
        self.assertEqual(8, data["analysis_fps"])
        self.assertEqual(40, data["window_fps"])
        self.assertEqual(120, data["worst_rolling_analysis_p95_ms"])
        self.assertEqual(4, data["seconds_without_p95"])
        self.assertEqual(4, data["seconds_below_10_analysis_fps"])
        self.assertEqual(300, data["peak_pss_mb"])
        self.assertEqual(3, data["peak_thermal_status"])

    def test_full_buffer(self):
        data = self.summarize("FRAME,back,480,640,2000,40,12,100,200,0\n" * 600)
        self.assertEqual(1200, data["sampled_seconds"])

    def test_malformed(self):
        with self.assertRaises(ValueError):
            self.summarize("")
        with self.assertRaises(ValueError):
            self.summarize("FRAME,back,480,640,2000,40,nan,120,240,0\n")


if __name__ == "__main__":
    unittest.main()
