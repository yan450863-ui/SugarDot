"""Package pinned Android llama.cpp assets and verify the delivered ELF closure."""

import argparse
import gzip
import hashlib
import io
import json
from pathlib import Path
import re
import subprocess
import tarfile
import zipfile


ARCHIVE_HASH = "a9c65dab3c90e33bc23c18f7495168f34e9576498e4c704b98b45c248aad242d"
ARCHIVE_NAME = "llama-b12977-android-arm64-vulkan-kleidiai-v1.tar.gz"
SOURCE_HASH = "4dbb399c78926173db017bf6305c2293193d6701def327ecb886790ec8016862"
CORE = {
    "libllama-server-impl.so", "libllama-common.so", "libllama.so",
    "libmtmd.so", "libggml.so", "libggml-base.so", "libggml-vulkan.so",
}
CPU_VARIANTS = {
    f"libggml-cpu-android_{variant}.so" for variant in (
        "armv8.0_1", "armv8.2_1", "armv8.2_2", "armv8.6_1", "armv9.0_1", "armv9.2_1", "armv9.2_2",
    )
}
SYSTEM = {"libc.so", "libm.so", "libdl.so", "liblog.so", "libandroid.so", "libvulkan.so"}


def sha256(path):
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def prepare(project, output):
    material = project / "构建资料/本地推理-Qwen3.5-4B"
    archive = material / "llama.cpp/acceleration" / ARCHIVE_NAME
    source = material / "llama.cpp/llama.cpp-v1.1.1-1579b025-source.tar.gz"
    assert sha256(archive) == ARCHIVE_HASH, "Native archive digest mismatch"
    assert sha256(source) == SOURCE_HASH, "Source archive digest mismatch"
    abi = output / "arm64-v8a"
    abi.mkdir(parents=True, exist_ok=True)
    notices = []
    native_files = set()
    with tarfile.open(archive) as bundle:
        for member in bundle:
            name = Path(member.name).name
            target = "liblocal-server.so" if name == "llama-server" else name
            if name == "llama-server" or name in CORE | CPU_VARIANTS:
                assert member.isfile(), f"Unexpected native entry {name}"
                (abi / target).write_bytes(bundle.extractfile(member).read())
                native_files.add(target)
            elif member.isfile() and member.name.startswith("licenses/"):
                notices.append(member.name + "\n" + bundle.extractfile(member).read().decode("utf-8"))
    assert native_files == {"liblocal-server.so"} | CORE | CPU_VARIANTS
    assert len(notices) >= 5, "Acceleration dependency licenses missing"
    for old_file in abi.glob("*.so"):
        if old_file.name not in native_files | {"liblocal-launcher.so"}:
            old_file.unlink()
    assets = project / "源码/local-model/src/main/assets"
    assets.mkdir(parents=True, exist_ok=True)
    notices.insert(0, "SugarDot Local\n\nQwen3.5-4B (Apache-2.0)\n" +
                   (material / "模型/LICENSE-Qwen3.5-4B.txt").read_text(encoding="utf-8"))
    with tarfile.open(source) as bundle:
        for member in bundle:
            relative = member.name.split("/", 1)[-1]
            if member.isfile() and (relative == "LICENSE" or relative.startswith("licenses/LICENSE-")):
                notices.append(relative + "\n" + bundle.extractfile(member).read().decode("utf-8", "replace"))
    (assets / "THIRD_PARTY_NOTICES.txt").write_text("\n\n".join(notices), encoding="utf-8")
    print("Pinned llama.cpp ARM64 assets prepared")


def pack(project, output, record):
    work = project / "work/local-model-acceleration"
    payloads = {name: (output / name).read_bytes() for name in {"llama-server"} | CORE | CPU_VARIANTS}
    for dependency in ("kleidiai", "vulkan-headers", "spirv-headers"):
        folder = work / "deps" / dependency
        for path in sorted(folder.rglob("*")):
            relative = path.relative_to(folder)
            if path.is_file() and (path.name.startswith("LICENSE") or relative.parts[0] == "LICENSES"):
                payloads[f"licenses/{dependency}/{relative.as_posix()}"] = path.read_bytes()
    provenance = json.loads(record.read_text(encoding="utf-8-sig"))
    provenance["files"] = {
        name: hashlib.sha256(payload).hexdigest() for name, payload in sorted(payloads.items())
    }
    payloads["native-build.json"] = json.dumps(provenance, indent=2).encode()
    compressed = io.BytesIO()
    with gzip.GzipFile(fileobj=compressed, mode="wb", mtime=0) as stream:
        with tarfile.open(fileobj=stream, mode="w") as bundle:
            for name, payload in sorted(payloads.items()):
                entry = tarfile.TarInfo(name)
                entry.mode = 0o755 if name == "llama-server" or name.endswith(".so") else 0o644
                entry.size = len(payload)
                bundle.addfile(entry, io.BytesIO(payload))
    archive = project / "构建资料/本地推理-Qwen3.5-4B/llama.cpp/acceleration" / ARCHIVE_NAME
    content = compressed.getvalue()
    if archive.exists():
        assert archive.read_bytes() == content, "Native archive already exists with different bytes"
    else:
        archive.write_bytes(content)
    print(json.dumps({"archive": str(archive), "sha256": sha256(archive), "bytes": len(content)}))


def verify(project, output, apk, record):
    readelf = project / "toolchains/ndk/android-ndk-r28c/toolchains/llvm/prebuilt/windows-x86_64/bin/llvm-readelf.exe"
    entries = {}
    with zipfile.ZipFile(apk) as bundle:
        native_names = [name for name in bundle.namelist() if name.startswith("lib/")]
        assert all(name.startswith("lib/arm64-v8a/") for name in native_names), "Unexpected ABI"
        assert "assets/THIRD_PARTY_NOTICES.txt" in bundle.namelist()
        assert not any(name.endswith(".gguf") for name in bundle.namelist()), "Model must remain external"
        for name in native_names:
            filename = Path(name).name
            original = output / "arm64-v8a" / filename
            if not original.exists():
                assert filename == "libandroidx.graphics.path.so", f"Unexpected native library {filename}"
                variant = apk.parent.name
                merged = f"源码/local-model/build/intermediates/merged_native_libs/{variant}/merge{variant.title()}NativeLibs/out"
                original = project / merged / name
            payload = bundle.read(name)
            assert hashlib.sha256(payload).hexdigest() == sha256(original), f"Changed native bytes {name}"
            assert payload[:6] == b"\x7fELF\x02\x01" and int.from_bytes(payload[18:20], "little") == 183
            elf = subprocess.check_output([str(readelf), "-d", "-lW", str(original)], text=True)
            dependencies = re.findall(r"Shared library: \[(.*?)\]", elf)
            alignment = [int(line.split()[-1], 16) for line in elf.splitlines() if line.strip().startswith("LOAD ")]
            assert alignment and min(alignment) >= 16384, f"16KB ELF alignment missing {name}"
            entries[filename] = {"sha256": sha256(original), "needed": dependencies, "loadAlignment": alignment}
        assert {"liblocal-server.so", "liblocal-launcher.so"} | CORE | CPU_VARIANTS <= entries.keys()
        for filename, entry in entries.items():
            assert set(entry["needed"]) <= entries.keys() | SYSTEM, f"Missing dependency for {filename}"
    data = {"apk": str(apk), "sha256": sha256(apk), "nativeLibraries": entries,
            "elfArchitecture": "AArch64", "alignment16KB": True, "dependencyClosure": True}
    record.write_text(json.dumps(data, indent=2), encoding="utf-8")
    print(f"Verified {len(entries)} ARM64 ELF files, dependency closure and 16KB alignment")


def source_state(project):
    repo = project / "源码"
    paths = [path for path in (repo / "local-model").rglob("*")
             if path.is_file() and "build" not in path.relative_to(repo / "local-model").parts
             and "__pycache__" not in path.parts]
    paths += [repo / name for name in (
        "settings.gradle.kts", "build.gradle.kts", "gradle.properties", "gradle/libs.versions.toml",
        "tools/build-linux.ps1", "tools/build-local-model.ps1", "tools/signing-certificate.sha256",
    )]
    files = {path.relative_to(repo).as_posix(): sha256(path) for path in sorted(paths)}
    digest = hashlib.sha256(json.dumps(files, sort_keys=True).encode()).hexdigest()
    return {"sha256": digest, "files": files}


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("action", choices=("prepare", "verify", "source-state", "pack"))
    parser.add_argument("--project", type=Path, required=True)
    parser.add_argument("--out", type=Path)
    parser.add_argument("--apk", type=Path)
    parser.add_argument("--record", type=Path)
    args = parser.parse_args()
    if args.action == "prepare":
        prepare(args.project, args.out)
    elif args.action == "pack":
        pack(args.project, args.out, args.record)
    elif args.action == "verify":
        verify(args.project, args.out, args.apk, args.record)
    else:
        print(json.dumps(source_state(args.project)))


if __name__ == "__main__":
    main()
