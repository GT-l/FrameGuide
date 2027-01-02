"""Select published bases and check the uploaded draft before making it public."""
from pathlib import Path
import hashlib
import json
import re
import sys

APK = "frameguide-release.apk"


def version(tag):
    if not isinstance(tag, str) or not re.fullmatch(r"v[0-9]{1,5}(?:\.[0-9]{1,5}){2}", tag):
        return ()
    return tuple(map(int, tag[1:].split(".")))


def select(releases, target):
    if not version(target) or not isinstance(releases, list):
        raise ValueError("Invalid releases or target")
    valid = {}
    for release in releases:
        tag = release.get("tag_name")
        if (not () < version(tag) < version(target) or not release.get("published_at")
                or release.get("draft") is not False or release.get("prerelease") is not False):
            continue
        assets = [a for a in release["assets"] if a["name"] == APK]
        if len(assets) != 1:
            continue
        asset = assets[0]
        digest = asset.get("digest") or ""
        if (asset.get("state") == "uploaded" and 1024 <= asset["size"] <= 512 * 1024 * 1024
                and re.fullmatch("sha256:[0-9a-f]{64}", digest)):
            valid[tag] = digest[7:]
    return sorted(valid.items(), key=lambda item: version(item[0]), reverse=True)[:3]


def verify(draft, tag, commit, directory):
    if (not version(tag) or draft.get("draft") is not True or draft.get("prerelease") is not False
            or draft.get("tag_name") != tag or draft.get("target_commitish") != commit):
        raise ValueError("Wrong release identity")
    files = {p.name: p for p in directory.iterdir() if p.is_file()}
    assets = draft["assets"]
    if (not {APK, "icon.png", "SHA256SUMS", "frameguide-deltas.json"} <= files.keys()
            or len(assets) != len(files) or {a["name"] for a in assets} != files.keys()):
        raise ValueError("Unexpected asset inventory")
    for asset in assets:
        path = files[asset["name"]]
        with path.open("rb") as source:
            digest = hashlib.sha256()
            for block in iter(lambda: source.read(1024 * 1024), b""):
                digest.update(block)
        if (asset["state"] != "uploaded" or not 0 < asset["size"] == path.stat().st_size
                or asset.get("digest") != "sha256:" + digest.hexdigest()):
            raise ValueError("Asset mismatch: " + path.name)


if __name__ == "__main__":
    data = json.load(sys.stdin)
    if sys.argv[1] == "select":
        for name, sha in select(data, sys.argv[2]):
            print(name, sha)
    elif sys.argv[1] == "verify":
        verify(data, sys.argv[2], sys.argv[3], Path(sys.argv[4]))
    else:
        sys.exit("Invalid operation")
