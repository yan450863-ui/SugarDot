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
import subprocess
import tempfile
import zipfile

ROOT = Path(__file__).resolve().parent.parent
PACKAGE = "io.github.jackwener.dsh.linux.standalone"
ENTRY = "node_modules/@dsh-android/bundle-android/main.mjs"


def make_payload(record, engine_dir, revision, notes):
    if record["applicationId"] != PACKAGE or record["buildType"] != "release" or record["source"]["dirty"]:
        raise ValueError("Use a verified clean Release build record for the target APK")
    abi = record["abi"]
    if abi != "arm64-v8a":
        raise ValueError("Public Agent updates currently support ARM64 only")
    if revision <= 0:
        raise ValueError("Revision must be a positive, increasing integer")
    archive = engine_dir / "engine.zip"
    size = archive.stat().st_size
    with archive.open("rb") as stream:
        sha = hashlib.file_digest(stream, "sha256").hexdigest()
    if not 0 < size <= 128 * 1024 * 1024:
        raise ValueError("Engine archive exceeds the phone limit")
    version = (engine_dir / "engine-version.txt").read_text().strip()
    if not re.fullmatch(r"[A-Za-z0-9][A-Za-z0-9._+\-]{0,127}", version) or "-linux-arm64-" not in version:
        raise ValueError("Engine version or architecture is invalid")
    with zipfile.ZipFile(archive) as bundle:
        names = bundle.namelist()
        if len(set(names)) != len(names) or len(names) > 100_000:
            raise ValueError("Duplicate entries or too many entries")
        for name in names:
            if name.startswith("/") or ".." in name.split("/") or "\\" in name or ":" in name or name == ".installed":
                raise ValueError("Invalid engine archive path")
        if sum(i.file_size for i in bundle.infolist()) > 512 * 1024 * 1024:
            raise ValueError("Unpacked engine exceeds the phone limit")
        if ENTRY not in names or bundle.read("engine-version.txt").decode().strip() != version:
            raise ValueError("Missing engine entry or wrong bundled version")
        bad = bundle.testzip()
        if bad:
            raise ValueError("Corrupt engine entry: " + bad)
    name = f"SugarDot-Agent-{revision}-{abi}.zip"
    return {
        "format": 1, "revision": revision, "version": version,
        "packageName": PACKAGE, "hostVersionCode": record["versionCode"], "abi": abi,
        "baseEngineSha256": record["engineSha256"].lower(),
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
    if record["signingCertificateSha256"] != certificate:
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
    manifest = args.out / "sugardot-engine-arm64-v8a.json"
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
