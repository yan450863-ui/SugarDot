import argparse
import hashlib
import json
import os
import shutil
import tempfile
from pathlib import Path
from urllib.request import Request, urlopen


RELEASE = "2026.11.26-2"
RELEASE_URL = f"https://github.com/sorsama/dsh-mobile-runtime/releases/download/{RELEASE}/"
MANIFEST_SHA = "41444c9881b6d9deee935db40999da0d05d7c2adb3410b7a92e895cf3515a345"
SIGNATURE_SHA = "3c2611595f764fe978c67763d31ec9fc9bab5321d612839d8c292ba6e6671a7f"


def file_sha256(path):
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def fetch(name, destination, expected_sha, size=None):
    if destination.is_file() and file_sha256(destination) == expected_sha:
        return
    destination.parent.mkdir(parents=True, exist_ok=True)
    request = Request(RELEASE_URL + name, headers={"User-Agent": "DSH-Android-Linux-runtime-builder"})
    handle, temp_name = tempfile.mkstemp(dir=destination.parent, prefix=destination.name + ".")
    temporary = Path(temp_name)
    try:
        print(f"Fetching {name}", flush=True)
        with os.fdopen(handle, "wb") as output, urlopen(request, timeout=60) as download:
            shutil.copyfileobj(download, output, 1024 * 1024)
        if (size is not None and temporary.stat().st_size != size) or file_sha256(temporary) != expected_sha:
            raise ValueError(f"Integrity check failed for {name}")
        temporary.replace(destination)
    finally:
        temporary.unlink(missing_ok=True)


def main():
    toolchains = Path(__file__).resolve().parent.parent / "toolchains" / "out"
    parser = argparse.ArgumentParser()
    parser.add_argument("--engine-out", type=Path, default=toolchains / "engine")
    parser.add_argument("--runtime-out", type=Path)
    parser.add_argument("--native-out", type=Path, default=toolchains / "jniLibs")
    parser.add_argument("--source-out", type=Path)
    parser.add_argument("--abi", action="append", choices=("arm64-v8a", "x86_64"))
    options = parser.parse_args()
    abis = options.abi or ["arm64-v8a"]
    assets = options.runtime_out or options.engine_out / "linux-runtime"
    manifest_file = assets / "manifest.json"
    fetch("manifest.json", manifest_file, MANIFEST_SHA)
    fetch("manifest.json.sig", assets / "manifest.json.sig", SIGNATURE_SHA)
    manifest = json.loads(manifest_file.read_bytes())
    for abi in abis:
        machine = manifest["archs"][abi]
        base = next(layer for layer in machine["layers"] if layer["name"] == "base")
        fetch(base["file"], assets / f"base-{abi}.tar.zst", base["sha256"], base["size"])
        for artifact in machine["proot"]:
            fetch(artifact["file"], options.native_out / abi / artifact["installAs"],
                  artifact["sha256"], artifact["size"])
    if options.source_out:
        for artifact in manifest["proot"]["sources"]:
            fetch(artifact["file"], options.source_out / artifact["file"],
                  artifact["sha256"], artifact["size"])


if __name__ == "__main__":
    main()
