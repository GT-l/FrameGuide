"""Reproducible local APK format tests using synthetic ZIP entries, no signing material."""
from pathlib import Path
import random
import runpy
import tempfile
import unittest
import zipfile

delta = runpy.run_path(str(Path(__file__).with_name("make-delta.py")))


class DeltaTest(unittest.TestCase):
    def setUp(self):
        folder = tempfile.TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        self.root = Path(folder.name)
        self.old = self.root / "old.apk"
        self.new = self.root / "new.apk"
        self.out = self.root / "result"
        self.shared = random.Random(128).randbytes(600000)

    def write(self, path, shared, prefix):
        with zipfile.ZipFile(path, "w") as apk:
            apk.writestr("AndroidManifest.xml", prefix)
            apk.writestr("lib/arm64-v8a/libexample.so", shared, compress_type=zipfile.ZIP_DEFLATED)
            apk.writestr("classes.dex", prefix * 600)
            apk.comment = prefix

    def test_copy_new_ranges_and_reject_damage(self):
        self.write(self.old, self.shared, b"old")
        self.write(self.new, self.shared, b"new metadata")
        info = delta["make"](self.new, "0.3.9", [("0.3.8", self.old)], self.out)
        patch = self.out / "frameguide-from-0.3.8.fgd"
        self.assertEqual(delta["digest"](patch), info["patches"][0]["patchSha"])
        self.assertEqual(delta["digest"](self.new), info["targetSha"])
        self.assertLess(patch.stat().st_size, self.new.stat().st_size // 5)
        delta["verify"](self.old, self.new, patch)
        self.write(self.old, self.shared[::-1], b"old")
        with self.assertRaises(ValueError):
            delta["verify"](self.old, self.new, patch)

    def test_skip_unprofitable_and_refuse_paths(self):
        self.write(self.old, self.shared, b"old")
        self.write(self.new, self.shared[::-1], b"new")
        info = delta["make"](self.new, "0.3.9", [("0.3.8", self.old)], self.out)
        self.assertFalse(info["patches"])
        self.assertEqual(["frameguide-deltas.json"], [p.name for p in self.out.iterdir()])
        for bad in ["../0.3.8", "0.3.9", "1.0.0"]:
            with self.assertRaises(ValueError):
                delta["make"](self.new, "0.3.9", [(bad, self.old)], self.out)


if __name__ == "__main__":
    unittest.main()
