import argparse
import hashlib
import json
import shutil
import zipfile
from pathlib import Path


def sha256(path):
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--abi", choices=("arm64-v8a", "x86_64"), required=True)
    parser.add_argument("--version", default="v1")
    parser.add_argument("--runtime", type=Path, required=True)
    parser.add_argument("--python", type=Path, required=True)
    parser.add_argument("--engine-out", type=Path, required=True)
    parser.add_argument("--out", type=Path, required=True)
    options = parser.parse_args()
    if not options.version.startswith("v") or not options.version[1:].isdigit():
        raise ValueError("Dependency version must be v followed by digits")
    manifest = json.loads((options.runtime / "manifest.json").read_bytes())
    python_manifest = json.loads((options.python / "python-layers.json").read_bytes())
    base = next(layer for layer in manifest["archs"][options.abi]["layers"] if layer["name"] == "base")
    python = python_manifest["archs"][options.abi]
    sources = {
        "manifest.json": options.runtime / "manifest.json",
        "manifest.json.sig": options.runtime / "manifest.json.sig",
        "python-layers.json": options.python / "python-layers.json",
        f"base-{options.abi}.tar.zst": options.runtime / f"base-{options.abi}.tar.zst",
        python["file"]: options.python / python["file"],
    }
    for filename, descriptor in [(f"base-{options.abi}.tar.zst", base), (python["file"], python)]:
        if sources[filename].stat().st_size != descriptor["size"] or sha256(sources[filename]) != descriptor["sha256"]:
            raise ValueError(f"Layer verification failed: {filename}")
    assets = options.engine_out / "linux-runtime"
    assets.mkdir(parents=True, exist_ok=True)
    for filename in ("manifest.json", "manifest.json.sig", "python-layers.json"):
        target = assets / filename
        if sources[filename].resolve() != target.resolve():
            shutil.copyfile(sources[filename], target)
    if any(assets.glob("*.tar.zst")):
        raise ValueError("Move large runtime layers out of engine-out assets before packaging")
    options.out.mkdir(parents=True, exist_ok=True)
    output = options.out / f"DSH-Linux-Dependencies-{options.version}-{options.abi}.zip"
    if output.is_file():
        with zipfile.ZipFile(output) as archive:
            expected_names = {"linux-runtime/" + filename for filename in sources}
            if len(archive.infolist()) != len(sources) or set(archive.namelist()) != expected_names:
                raise ValueError("Existing dependency package has different entries")
            for filename, source in sources.items():
                with archive.open("linux-runtime/" + filename) as content:
                    actual = hashlib.file_digest(content, "sha256").hexdigest()
                if actual != sha256(source):
                    raise ValueError("Dependency contents changed; use a new dependency version")
        print(f"Reusing {output.name}: {sha256(output)}")
        return
    with zipfile.ZipFile(output, "w", compression=zipfile.ZIP_STORED) as archive:
        for filename, source in sources.items():
            entry = zipfile.ZipInfo("linux-runtime/" + filename, (2026, 11, 29, 0, 0, 0))
            entry.compress_type = zipfile.ZIP_STORED
            with source.open("rb") as content, archive.open(entry, "w", force_zip64=True) as destination:
                shutil.copyfileobj(content, destination, 1024 * 1024)
    print(f"{output.name}: {sha256(output)}")


if __name__ == "__main__":
    main()
