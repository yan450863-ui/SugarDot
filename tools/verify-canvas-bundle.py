#!/usr/bin/env python3
"""Verify the canvas code embedded in a SugarDot APK without running the APK."""
import argparse
import hashlib
import io
import json
import re
import sys
import zipfile
from pathlib import Path

# A Windows checkout can supply CRLF, while Git stores these files with LF.
CANVAS_MODULES = {
    "plugin-workspace/canvas.js": "canvas",
    "prompts/reply-visual.js": "skill",
}
MAX_ENGINE = 256 * 1024 * 1024
MAX_MODULE = 1024 * 1024
HEX_SHA256 = re.compile(r"[0-9a-fA-F]{64}")


def digest(path):
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def read_entry(archive, name, limit):
    matches = [entry for entry in archive.infolist() if entry.filename == name]
    if len(matches) != 1 or matches[0].is_dir():
        raise ValueError(f"expected exactly one file at {name}")
    if matches[0].file_size > limit:
        raise ValueError(f"unexpectedly large archive entry: {name}")
    return archive.read(matches[0])


def normalized_sha(data):
    return hashlib.sha256(data.replace(b"\r\n", b"\n")).hexdigest()


def check(apk_path, source_root, staged_engine=None, build_record=None):
    apk_sha = digest(apk_path)
    with zipfile.ZipFile(apk_path) as apk:
        engine_bytes = read_entry(apk, "assets/engine.zip", MAX_ENGINE)
        engine_sha = hashlib.sha256(engine_bytes).hexdigest()
        marker = read_entry(apk, "assets/engine.sha256", 256).decode("ascii").split()
    if not marker or not HEX_SHA256.fullmatch(marker[0]) or marker[0].lower() != engine_sha:
        raise ValueError(f"APK engine checksum marker does not match embedded engine.zip ({engine_sha})")
    if staged_engine is not None and digest(staged_engine) != engine_sha:
        raise ValueError(f"APK engine.zip ({engine_sha}) differs from the staged engine bundle")

    if build_record is not None:
        record = json.loads(build_record.read_text(encoding="utf-8-sig"))
        if not isinstance(record, dict) or not isinstance(record.get("apk"), dict):
            raise ValueError("invalid build record")
        if str(record["apk"].get("sha256", "")).lower() != apk_sha:
            raise ValueError(f"build record does not describe this APK ({apk_sha})")
        if str(record.get("engineSha256", "")).lower() != engine_sha:
            raise ValueError(f"build record engine checksum differs from the APK ({engine_sha})")

    matches = {}
    with zipfile.ZipFile(io.BytesIO(engine_bytes)) as engine:
        for relative, key in CANVAS_MODULES.items():
            source = source_root / "js" / "packages" / relative
            entry = "node_modules/@dsh-android/" + relative
            actual = normalized_sha(read_entry(engine, entry, MAX_MODULE))
            expected = normalized_sha(source.read_bytes())
            if actual != expected:
                raise ValueError(
                    f"{entry} differs from this checkout (APK SHA-256 {apk_sha}, "
                    f"engine SHA-256 {engine_sha}, bundled module SHA-256 {actual}, source SHA-256 {expected})"
                )
            matches[key + "Sha256"] = actual

    result = {"apkSha256": apk_sha, "engineSha256": engine_sha, "canvasBundle": matches}
    if build_record is not None:
        result["buildRecordVersionName"] = record.get("versionName")
        result["buildRecordVersionCode"] = record.get("versionCode")
    return result


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--apk", type=Path, required=True)
    parser.add_argument("--source-root", type=Path, default=Path(__file__).resolve().parents[1])
    parser.add_argument("--staged-engine", type=Path)
    parser.add_argument("--build-record", type=Path)
    args = parser.parse_args()
    try:
        print(json.dumps(check(args.apk, args.source_root, args.staged_engine, args.build_record)))
    except (OSError, ValueError, zipfile.BadZipFile, NotImplementedError, RuntimeError) as exc:
        parser.exit(1, f"Canvas bundle verification failed: {exc}\n")


if __name__ == "__main__":
    main()
