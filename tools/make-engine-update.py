#!/usr/bin/env python3
"""Prepare a signed Agent update from build-engine output; does not upload or publish anything."""
import argparse
import base64
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import stat
import subprocess
import tempfile
import zipfile

ROOT = Path(__file__).resolve().parent.parent
PACKAGE = "io.github.jackwener.dsh.linux.standalone"
ENGINE_RUNTIME = "android-node24-v1"
ARM64 = "arm64-v8a"
BUNDLE = "node_modules/@dsh-android/bundle-android"
ENTRY = f"{BUNDLE}/main.mjs"
PRELOAD = f"{BUNDLE}/android-env.cjs"
SHA256 = re.compile(r"[0-9a-fA-F]{64}")
ENGINE_VERSION = re.compile(r"0\.2\.2-rc\.5-android-arm64-[0-9a-f]{10}")
MAX_LONG = (1 << 63) - 1
MAX_ARCHIVE = 128 * 1024 * 1024


def check_launch_files(bundle):
    for path in (ENTRY, PRELOAD):
        entries = [item for item in bundle.infolist() if item.filename == path]
        if len(entries) != 1:
            raise ValueError(f"Expected exactly one {path}")
        item = entries[0]
        if (not item.file_size or item.is_dir() or item.external_attr & 0x10 or
                stat.S_IFMT(item.external_attr >> 16) not in (0, stat.S_IFREG)):
            raise ValueError(f"Expected a non-empty regular file at {path}")


def make_payload(record, engine_dir, revision, notes):
    source = record.get("source")
    if (record.get("applicationId") != PACKAGE or record.get("buildType") != "release" or
            not isinstance(source, dict) or source.get("dirty") is not False):
        raise ValueError("Use a verified clean Release build record for the target APK")
    if record.get("engineRuntime") != ENGINE_RUNTIME:
        raise ValueError(f"Host build must declare engineRuntime={ENGINE_RUNTIME}")
    abi = record.get("abi")
    if abi != ARM64:
        raise ValueError("Public Agent updates currently support ARM64 only")
    version_code = record.get("versionCode")
    if type(version_code) is not int or not 0 < version_code <= MAX_LONG:
        raise ValueError("Host build must have a positive integer versionCode")
    base_sha = record.get("engineSha256")
    if not isinstance(base_sha, str) or not SHA256.fullmatch(base_sha):
        raise ValueError("Host build must include the built-in engine SHA-256")
    if type(revision) is not int or not 0 < revision <= MAX_LONG:
        raise ValueError("Revision must be a positive, increasing integer")
    archive = engine_dir / "engine.zip"
    if not archive.is_file():
        raise ValueError("Missing engine.zip")
    size = archive.stat().st_size
    if not 0 < size <= MAX_ARCHIVE:
        raise ValueError("Engine archive exceeds the phone limit")
    with archive.open("rb") as stream:
        sha = hashlib.file_digest(stream, "sha256").hexdigest()
    if sha == base_sha.lower():
        raise ValueError("The update is identical to the built-in engine")
    version = (engine_dir / "engine-version.txt").read_text(encoding="utf-8").strip()
    if not ENGINE_VERSION.fullmatch(version):
        raise ValueError("Engine version must identify 0.2.2-rc.5, Android Node 24, ARM64 and a 10-character source digest")
    with zipfile.ZipFile(archive) as bundle:
        names = bundle.namelist()
        if len(set(names)) != len(names) or len(names) > 100_000:
            raise ValueError("Duplicate entries or too many entries")
        for name in names:
            parts = name.removesuffix("/").split("/")
            if (any(p in ("", ".", "..") for p in parts) or "\\" in name or ":" in name or parts[0] == ".installed"):
                raise ValueError("Invalid engine archive path")
            if name.endswith((".node", ".so")) or ".so." in parts[-1]:
                raise ValueError("Native libraries belong in the Android APK")
        if sum(i.file_size for i in bundle.infolist()) > 512 * 1024 * 1024:
            raise ValueError("Unpacked engine exceeds the phone limit")
        check_launch_files(bundle)
        if ("engine-version.txt" not in names or bundle.getinfo("engine-version.txt").file_size > 128
                or bundle.read("engine-version.txt").decode().strip() != version):
            raise ValueError("Missing or wrong bundled version")
        bad = bundle.testzip()
        if bad:
            raise ValueError("Corrupt engine entry: " + bad)
    name = f"SugarDot-Agent-{revision}-{abi}.zip"
    return {
        "format": 2, "revision": revision, "version": version,
        "packageName": PACKAGE, "hostVersionCode": version_code, "abi": abi,
        "runtime": ENGINE_RUNTIME, "baseEngineSha256": base_sha.lower(),
        "sha256": sha, "size": size,
        "url": f"https://github.com/yan450863-ui/SugarDot/releases/download/agent-engine-{revision}/{name}",
        "notes": notes,
    }, name


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--host-build", type=Path, required=True)
    parser.add_argument("--engine-out", type=Path, required=True)
    parser.add_argument("--revision", type=int, required=True)
    parser.add_argument("--notes-zh", type=Path, required=True)
    parser.add_argument("--notes-en", type=Path)
    parser.add_argument("--out", type=Path, required=True)
    args = parser.parse_args()
    record = json.loads(args.host_build.read_text(encoding="utf-8-sig"))
    notes = {"zh": args.notes_zh.read_text(encoding="utf-8").strip()}
    if args.notes_en:
        notes["en"] = args.notes_en.read_text(encoding="utf-8").strip()
    payload, name = make_payload(record, args.engine_out, args.revision, notes)
    certificate = (ROOT / "tools/signing-certificate.sha256").read_text().strip().lower()
    if record.get("signingCertificateSha256") != certificate:
        raise ValueError("Host APK does not use the fixed SugarDot signing certificate")
    raw = json.dumps(payload, ensure_ascii=False, separators=(",", ":")).encode("utf-8")
    java = str(Path(os.environ["JAVA_HOME"]) / "bin" / ("java.exe" if os.name == "nt" else "java")) if os.environ.get("JAVA_HOME") else "java"
    with tempfile.TemporaryDirectory(prefix="sugardot-engine-") as temp:
        payload_path, signature_path = Path(temp) / "payload.json", Path(temp) / "signature"
        payload_path.write_bytes(raw)
        subprocess.run([java, str(ROOT / "tools/EngineUpdateSigner.java"), str(payload_path), str(signature_path), certificate], check=True)
        envelope = json.dumps({"payload": base64.b64encode(raw).decode(), "signature": base64.b64encode(signature_path.read_bytes()).decode()}, indent=2) + "\n"
    if len(envelope.encode()) > 256 * 1024:
        raise ValueError("Manifest exceeds the phone limit")
    manifest = args.out / f"sugardot-engine-{ARM64}.json"
    artifact = args.out / name
    if manifest.exists() or artifact.exists():
        raise FileExistsError("Engine release files already exist; use a new output directory")
    args.out.mkdir(parents=True, exist_ok=True)
    shutil.copyfile(args.engine_out / "engine.zip", artifact)
    if hashlib.sha256(artifact.read_bytes()).hexdigest() != payload["sha256"]:
        raise ValueError("Engine archive changed while preparing the release")
    manifest.write_text(envelope, encoding="utf-8")
    print(f"Prepared {name} and {manifest.name}; no upload performed.")


if __name__ == "__main__":
    main()
