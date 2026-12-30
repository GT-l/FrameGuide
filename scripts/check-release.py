"""Verify release identity before GitHub publication. Never modify existing tags or assets."""
import json
from pathlib import Path
import re
import subprocess
import sys

TAG = re.compile(r"v(\d+)\.(\d+)\.(\d+)")


def git(*args):
    return subprocess.check_output(["git", *args], text=True).strip()


def check(tag, element, notes, tags):
    if not TAG.fullmatch(tag) or tag != "v" + element["versionName"]:
        raise ValueError("APK version does not match RELEASE_TAG")
    code = int(element["versionCode"])
    if (not re.search(rf"(?<![.\w]){re.escape(tag)}(?![.\d])", notes) or
            not re.search(rf"(?:版本代码|versionCode)\s*[:：=]?\s*{code}(?!\d)", notes)):
        raise ValueError("Release notes must include the exact label and versionCode")
    version = lambda s: tuple(map(int, TAG.fullmatch(s).groups()))
    previous = max((t for t in tags if t != tag and TAG.fullmatch(t)), key=version, default=None)
    if previous:
        old = git("show", f"{previous}:app/build.gradle")
        old_code = re.search(r"(?m)^\s*versionCode\s+(\d+)\b", old)
        if not old_code or code <= int(old_code[1]) or version(tag) <= version(previous):
            raise ValueError(f"Both versionCode and tag must advance beyond {previous}")
    if tag in tags and git("rev-list", "-n1", tag) != git("rev-parse", "HEAD"):
        raise ValueError(f"{tag} points to another commit. Increment the version and add release notes.")


if __name__ == "__main__":
    tag = sys.argv[1]
    if not TAG.fullmatch(tag):
        sys.exit("Invalid release tag")
    metadata = Path("app/build/outputs/apk/release/output-metadata.json")
    notes = Path(f"docs/releases/{tag}.md")
    check(tag, json.loads(metadata.read_text())["elements"][0], notes.read_text(), git("tag", "-l").splitlines())
    print(f"{tag}: release identity verified")
