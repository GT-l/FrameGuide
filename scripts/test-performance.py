"""Synthetic CSV checks. Run with python3 scripts/test-performance.py."""
import runpy
import tempfile
import unittest
from pathlib import Path

diagnostics = runpy.run_path(str(Path(__file__).with_name("check-performance.py")))
report, assess = diagnostics["report"], diagnostics["assess"]
header = "mode,camera,width,height,interval_ms,window_fps,analysis_fps,p95_ms,pss_mb,thermal\n"


class DiagnosticsTest(unittest.TestCase):
    def summarize(self, rows, columns=header):
        with tempfile.TemporaryDirectory() as folder:
            path = Path(folder) / "metrics.csv"
            path.write_text(columns + rows, encoding="utf-8")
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

    def test_analysis_breakdown(self):
        columns = header.strip() + ",processed_frames,throttled_frames,rejected_frames,worker_total_ms,model_total_ms\n"
        row = "FRAME,back,480,640,2000,40,12,100,240,0,"
        data = self.summarize(row + "24,2,0,1680,1200\n" + row + "26,0,2,1820,1300\n", columns)
        self.assertEqual(2, data["throttled_frames"])
        self.assertEqual(2, data["rejected_frames"])
        self.assertEqual(70, data["mean_worker_ms"])
        self.assertEqual(50, data["mean_model_ms"])
        self.assertIsNone(self.summarize(row+"0,0,0,0,0\n", columns)["mean_model_ms"])
        with self.assertRaises(ValueError):
            self.summarize(row + "24,0,0,1000,1200\n", columns)

    def test_full_buffer(self):
        data = self.summarize("FRAME,back,480,640,2000,40,12,100,200,0\n" * 600)
        self.assertEqual(1200, data["sampled_seconds"])
        self.assertEqual("pass", assess(data, "person", True))

    def test_occupancy_is_not_inferred_from_low_fps(self):
        data = self.summarize("FRAME,back,480,640,2000,40,4.995,120,200,0\n" * 600)
        self.assertEqual("record-only", assess(data, "empty", True))
        self.assertEqual("fail", assess(data, "person", True))
        self.assertEqual("record-only", assess(data, None, False))
        with self.assertRaises(ValueError):
            assess(data, None, True)

    def test_malformed(self):
        with self.assertRaises(ValueError):
            self.summarize("")
        with self.assertRaises(ValueError):
            self.summarize("FRAME,back,480,640,2000,40,nan,120,240,0\n")


if __name__ == "__main__":
    unittest.main()
