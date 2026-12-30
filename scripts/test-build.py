"""Offline regression tests for APK and release checks. No SDK or signing secrets required."""
from contextlib import redirect_stdout
import hashlib
import io
from pathlib import Path
import runpy
import struct
import subprocess
from tempfile import TemporaryDirectory
import unittest
from unittest.mock import patch
from zipfile import ZipFile, ZIP_DEFLATED

HERE = Path(__file__).resolve().parent
apk = runpy.run_path(str(HERE / "check-apk.py"))
release = runpy.run_path(str(HERE / "check-release.py"))["check"]


def library(abi, align=None):
    elf, machine, page = apk["ABIS"][abi]
    h = bytearray(64)
    h[:6] = b"\x7fELF" + bytes((elf, 1))
    struct.pack_into("<H", h, 18, machine)
    if elf == 2:
        struct.pack_into("<Q", h, 32, 64)
        struct.pack_into("<HH", h, 54, 56, 1)
        return h + struct.pack("<II6Q", 1, 4, 0, 0, 0, 0, 0, align or page)
    struct.pack_into("<I", h, 28, 64)
    struct.pack_into("<HH", h, 42, 32, 1)
    return h + struct.pack("<8I", 1, 0, 0, 0, 0, 0, 4, align or page)


class BuildChecks(unittest.TestCase):
    def test_verify_all_elf_classes(self):
        for abi, (_, _, page) in apk["ABIS"].items():
            name = f"lib/{abi}/test.so"
            apk["check_library"](io.BytesIO(library(abi)), name)
            with self.assertRaises(ValueError):
                apk["check_library"](io.BytesIO(library(abi, page // 2)), name)

    def verify(self, name="assets/pose01.task", method=0, extra=False, content=b"data"):
        with TemporaryDirectory() as work:
            path = Path(work) / "test.apk"
            with ZipFile(path, "w") as package:
                package.writestr(name, content, method)
                if extra:
                    package.writestr("assets/nested/unknown.task", b"?")
                for abi in apk["ABIS"]:
                    for lib in ("libopencv_java4.so", "libmediapipe_tasks_vision_jni.so"):
                        package.writestr(f"lib/{abi}/{lib}", library(abi), ZIP_DEFLATED)
            expected = {name: hashlib.sha256(b"data").hexdigest()}
            verify = apk["verify"]
            with patch.dict(verify.__globals__, models=lambda: expected), redirect_stdout(io.StringIO()):
                verify(path)

    def test_model_set_offset_compression_and_hash(self):
        self.verify("assets/pose01.task")  # 30 + 18 = 48
        for change in ({"name": "assets/pose1.task"}, {"method": ZIP_DEFLATED},
                       {"extra": True}, {"content": b"other"}):
            with self.subTest(change=change), self.assertRaises(ValueError):
                self.verify(**change)

    def test_permission_names_and_androidx_protection(self):
        lines = "".join(f"uses-permission: name='{name}'\n" for name in apk["SYSTEM"])
        declaration = f'''    E: permission (line=26)
      A: android:name(0x01010003)="{apk["RECEIVER"]}"
      A: android:protectionLevel(0x01010009)=(type 0x11)0x2
'''
        uses = lines + f"uses-permission: name='{apk['RECEIVER']}'\n"
        test = apk["check_permissions"]
        with redirect_stdout(io.StringIO()):
            test(uses, declaration)
        for unknown in ("vendor.some.Permission", "android.permission.SENSOR2", "android.permission.foo"):
            with self.assertRaises(ValueError):
                test(lines + f"uses-permission-sdk-23: name='{unknown}'\n", declaration)
        with self.assertRaises(ValueError):
            test(uses, declaration.replace("0x2", "0x0"))
        with self.assertRaises(ValueError):
            test(lines.replace("RECORD_AUDIO", "CAMERA"), declaration)

    def test_skip_flags_refused_before_gradle(self):
        for arg in ("-x", "--exclude-task=:app:lintDebug", "--dry-run", "--", "-I"):
            result = subprocess.run(["bash", HERE / "cloud-build.sh", arg], capture_output=True)
            self.assertEqual(result.returncode, 2)
            self.assertIn("不支持的构建参数", result.stderr.decode())

    def test_stale_release_and_reused_tag(self):
        element = {"versionName": "0.3.5", "versionCode": 8}
        notes = "v0.3.5 版本代码 8"
        def git(command, *args):
            return {"show": "versionCode 7", "rev-list": "old", "rev-parse": "current"}[command]
        with patch.dict(release.__globals__, git=git):
            release("v0.3.5", element, notes, ["v0.3.4"])
            with self.assertRaises(ValueError):
                release("v0.3.5", element, notes, ["v0.3.4", "v0.3.5"])
            with self.assertRaises(ValueError):
                release("v0.3.5", dict(element, versionCode=7), "v0.3.5 版本代码 7", ["v0.3.4"])
            with self.assertRaises(ValueError):
                release("v0.3.5", element, "v0.3.4 版本代码 7", ["v0.3.4"])
            with self.assertRaises(ValueError):
                release("v0.3.5", element, "v0.3.50 版本代码 8", ["v0.3.4"])


if __name__ == "__main__":
    unittest.main()
