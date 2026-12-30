"""Container parsing tests independent of FFmpeg or private samples."""
import runpy
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

check = runpy.run_path(str(Path(__file__).with_name("check-motion.py")))["check"]


def fixture(gain=True, trailer=b"", stamp=250000):
    jpeg_end = bytes.fromhex("ffd9")
    extra = bytes.fromhex("ffd8ffd9") + bytes(16) if gain else b""
    item = '<c:Item i:Mime="image/jpeg" i:Semantic="GainMap" i:Length="20"/>' if gain else ""
    fields = (f'o:OLivePhotoVersion="2" o:MotionPhotoOwner="oplus" o:VideoLength="4" '
              f'o:MotionPhotoPrimaryPresentationTimestampUs="{stamp}"' if gain else
              f'g:MicroVideoOffset="4" g:MicroVideoPresentationTimestampUs="{stamp}"')
    xml = f'''<x xmlns:r="http://www.w3.org/1999/02/22-rdf-syntax-ns#"
        xmlns:c="http://ns.google.com/photos/1.0/container/"
        xmlns:i="http://ns.google.com/photos/1.0/container/item/"
        xmlns:g="http://ns.google.com/photos/1.0/camera/"
        xmlns:o="http://ns.oplus.com/photos/1.0/camera/">
        <r:Description g:MotionPhoto="1" g:MotionPhotoPresentationTimestampUs="250000" {fields}>
        <c:Item i:Mime="image/jpeg" i:Semantic="Primary"/>{item}
        <c:Item i:Mime="video/mp4" i:Semantic="MotionPhoto" i:Length="{4+len(trailer)}"/>
        </r:Description></x>'''
    data = check.__globals__["XMP_HEADER"] + xml.encode()
    return (bytes.fromhex("ffd8ffe1") + (len(data)+2).to_bytes(2,"big") + data +
            bytes.fromhex("ffda") + jpeg_end + extra + b"clip" + trailer)


class MotionCheck(unittest.TestCase):
    def verify(self, data):
        def fake(video, orientation, audio, motion):
            self.assertTrue(motion and audio)
            self.assertEqual(video.read_bytes(), b"clip")
            return dict(duration=1)
        with tempfile.TemporaryDirectory() as d, patch.dict(check.__globals__, inspect=fake), patch("subprocess.run"):
            path = Path(d)/"photo.jpg"
            path.write_bytes(data)
            return check(path, True)

    def test_standard_and_vendor_boundaries(self):
        self.assertEqual(self.verify(fixture(False))["profile"], "Google")
        for tail in (b"", (8).to_bytes(4,"big")+b"data"):
            self.assertEqual(self.verify(fixture(trailer=tail))["profile"], "OLive2")

    def test_reject_bad_offsets_timestamps_and_static_jpeg(self):
        for data in (fixture(trailer=b"junk"), fixture(stamp=0), fixture(False,stamp=1),
                     fixture().replace(b'Length="20"',b'Length="19"'), fixture()[:-1],
                     bytes.fromhex("ffd8ffdaffd9")):
            with self.assertRaises(ValueError):
                self.verify(data)


if __name__ == "__main__":
    unittest.main()
