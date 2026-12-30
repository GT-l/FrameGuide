"""Reproduce offline video checks using synthetic fixtures and FFmpeg 7 or later."""
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest


class VideoCheck(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        folder = tempfile.TemporaryDirectory()
        cls.addClassCleanup(folder.cleanup)
        cls.root = Path(folder.name)

        def fixture(name, *args):
            subprocess.run(["ffmpeg", "-nostdin", "-v", "error", *args, name], cwd=cls.root, check=True)

        fixture("land.mp4", "-f", "lavfi", "-i", "testsrc2=size=640x360:rate=30",
                "-t", "1.5", "-an", "-c:v", "libx264", "-threads", "2")
        fixture("portrait.mp4", "-display_rotation:v:0", "90", "-i", "land.mp4", "-c", "copy")
        fixture("audio.mp4", "-i", "land.mp4", "-f", "lavfi", "-i", "anullsrc",
                "-shortest", "-c:v", "copy", "-c:a", "aac")
        fixture("tone.mp4", "-i", "land.mp4", "-f", "lavfi", "-i", "sine=frequency=550",
                "-shortest", "-c:v", "copy", "-c:a", "aac")
        fixture("late.mp4","-i","land.mp4","-itsoffset","0.35","-i","tone.mp4",
                "-map","0:v","-map","1:a","-c","copy")
        (cls.root / "broken.mp4").write_bytes((cls.root / "land.mp4").read_bytes()[:160])

    def check_video(self, name, orientation, *args):
        return subprocess.run([sys.executable, str(Path(__file__).with_name("check-video.py")),
                               str(self.root / name), "--orientation", orientation, *args],
                              capture_output=True, text=True)

    def test_landscape_and_rotated_portrait(self):
        for name, orientation in [("land.mp4", "landscape"), ("portrait.mp4", "portrait")]:
            with self.subTest(orientation=orientation):
                result = self.check_video(name, orientation)
                self.assertEqual(result.returncode, 0, result.stderr)
                self.assertIn('"frames": 45', result.stdout)
                self.assertIn('"fps": 30.0', result.stdout)

    def test_verify_sound_and_actual_output(self):
        flags = ("--require-audio","--size","640x360","--fps","30","--min-duration","1")
        result = self.check_video("tone.mp4","landscape",*flags)
        self.assertEqual(result.returncode,0,result.stderr)
        for name in ("land.mp4","audio.mp4"):
            self.assertNotEqual(self.check_video(name,"landscape",*flags).returncode,0)

    def test_reject_overstated_specs(self):
        for option,value in [("--size","3840x2160"),("--fps","60"),("--min-duration","1200")]:
            self.assertNotEqual(self.check_video("land.mp4","landscape",option,value).returncode,0)

    def test_reject_shifted_track_even_with_equal_durations(self):
        result = self.check_video("late.mp4","landscape","--require-audio")
        self.assertNotEqual(result.returncode,0)
        self.assertIn("audio timing mismatch",result.stderr)

    def test_reject_audio(self):
        result = self.check_video("audio.mp4", "landscape")
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("unexpected audio track", result.stderr)

    def test_reject_wrong_orientation(self):
        result = self.check_video("land.mp4", "portrait")
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("expected portrait", result.stderr)

    def test_reject_truncated_file(self):
        result = self.check_video("broken.mp4", "landscape")
        self.assertNotEqual(result.returncode, 0)


if __name__ == "__main__":
    unittest.main()
