"""Offline checks for selecting release bases and validating uploaded assets."""
import hashlib
from pathlib import Path
import runpy
import tempfile
import unittest

here = Path(__file__).parent
release = runpy.run_path(str(here / "release-deltas.py"))
delta = runpy.run_path(str(here / "make-delta.py"))
apk = release["APK"]


def asset(name, data):
    return dict(name=name, size=len(data), state="uploaded",
                digest="sha256:" + hashlib.sha256(data).hexdigest())


class Publication(unittest.TestCase):
    def test_recent_stable_only(self):
        good = dict(assets=[asset(apk, bytes(1024))], published_at="today", draft=False, prerelease=False)
        entries = [dict(good, tag_name=t) for t in
                   ("v0.3.6", "v0.3.7", "v0.3.8", "v0.3.10", "v0.3.12", "v1.0.0", "v0.3.11-rc", "../v0.3.11")]
        for change in (dict(draft=True), dict(prerelease=True), dict(published_at=None),
                       dict(assets=[]), dict(assets=good["assets"]*2),
                       dict(assets=[dict(good["assets"][0], digest=None)]),
                       dict(assets=[asset(apk, bytes(1023))])):
            entries.append(dict(good, tag_name="v0.3.11", **change))
        selected = release["select"](entries, "v0.3.12")
        self.assertEqual([tag for tag, _ in selected], ["v0.3.10", "v0.3.8", "v0.3.7"])

    def test_empty_manifest_and_duplicate_base(self):
        with tempfile.TemporaryDirectory() as name:
            root = Path(name)
            target = root / apk
            target.write_bytes(bytes(4096))
            self.assertEqual(delta["make"](target, "0.3.10", [], root)["patches"], [])
            with self.assertRaises(ValueError):
                delta["make"](target, "0.3.10", [("0.3.8", target)] * 2, root)

    def test_draft_and_every_attachment(self):
        with tempfile.TemporaryDirectory() as name:
            root = Path(name)
            files = [asset(n, n.encode()) for n in
                     (apk, "icon.png", "SHA256SUMS", "frameguide-deltas.json", "frameguide-from-0.3.8.fgd")]
            for f in files:
                (root / f["name"]).write_bytes(f["name"].encode())
            good = dict(tag_name="v0.3.10", target_commitish="sha", draft=True, prerelease=False, assets=files)

            def check(**changes):
                release["verify"](dict(good, **changes), "v0.3.10", "sha", root)

            check()
            for change in (dict(tag_name="v0.3.9"), dict(target_commitish="main"), dict(draft=False),
                           dict(prerelease=True), dict(assets=files[:-1]), dict(assets=files+[files[0]])):
                with self.assertRaises(ValueError):
                    check(**change)
            for change in (dict(state="new"), dict(digest=None), dict(size=0), dict(digest="sha256:"+"a"*64)):
                with self.assertRaises(ValueError):
                    check(assets=files[:-1]+[dict(files[-1], **change)])


if __name__ == "__main__":
    unittest.main()
