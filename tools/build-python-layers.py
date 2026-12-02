import argparse
import hashlib
import json
import lzma
import subprocess
import tarfile
from pathlib import Path
from urllib.request import Request, urlopen


ARCHITECTURES = {"arm64-v8a": "arm64", "x86_64": "amd64"}
INRELEASE_SHA256 = "bfacad4ca61899ce20d4a0d439f29339f66541561b67506364efb88e27dee870"


def digest(path):
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def package_index(path):
    packages = {}
    with lzma.open(path, "rt", encoding="utf-8") as stream:
        for paragraph in stream.read().split("\n\n"):
            fields = {}
            for line in paragraph.splitlines():
                if line and not line.startswith(" ") and ": " in line:
                    key, value = line.split(": ", 1)
                    fields[key] = value
            if "Package" in fields:
                packages[fields["Package"]] = fields
    return packages


def download(url, target, expected_sha, expected_size):
    if target.exists() and target.stat().st_size == expected_size and digest(target) == expected_sha:
        return
    target.parent.mkdir(parents=True, exist_ok=True)
    temporary = target.with_suffix(target.suffix + ".partial")
    request = Request(url, headers={"User-Agent": "DSH-Android-Linux-dependency-builder"})
    with urlopen(request, timeout=60) as response, temporary.open("wb") as output:
        while chunk := response.read(1024 * 1024):
            output.write(chunk)
    if temporary.stat().st_size != expected_size or digest(temporary) != expected_sha:
        raise ValueError(f"Downloaded package failed verification: {target.name}")
    temporary.replace(target)


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--cache", type=Path, required=True)
    parser.add_argument("--selection", type=Path, required=True)
    parser.add_argument("--out", type=Path, required=True)
    parser.add_argument("--tar", default="tar")
    options = parser.parse_args()
    selection = json.loads(options.selection.read_text(encoding="utf-8"))
    options.out.mkdir(parents=True, exist_ok=True)
    release = options.cache / "InRelease"
    if digest(release) != INRELEASE_SHA256:
        raise ValueError("Debian InRelease does not match the verified release")
    release_text = release.read_text(encoding="utf-8")
    sha_section = release_text.split("SHA256:\n", 1)[1].split("\n-----BEGIN PGP SIGNATURE-----", 1)[0]
    checksums = {row.split()[2]: (row.split()[0], int(row.split()[1]))
                 for row in sha_section.splitlines() if len(row.split()) == 3}
    result = {"schemaVersion": 1, "releaseId": "python-2026-11-29-1", "archs": {}}
    for abi, deb_arch in ARCHITECTURES.items():
        index = options.cache / f"Packages-{deb_arch}.xz"
        expected_sha, expected_size = checksums[f"main/binary-{deb_arch}/Packages.xz"]
        if index.stat().st_size != expected_size or digest(index) != expected_sha:
            raise ValueError(f"Debian Packages index verification failed: {deb_arch}")
        packages = package_index(index)
        records = []
        archive_path = options.out / f"python-{abi}.tar"
        with tarfile.open(archive_path, "w", format=tarfile.GNU_FORMAT) as archive:
            for name in selection[abi]:
                package = packages[name]
                filename = Path(package["Filename"]).name
                source = options.cache / deb_arch / filename
                url = "https://deb.debian.org/debian/" + package["Filename"]
                size = int(package["Size"])
                download(url, source, package["SHA256"], size)
                member = tarfile.TarInfo("opt/dsh-python/packages/" + filename)
                member.size = size
                member.mode = 0o644
                member.mtime = 0
                with source.open("rb") as payload:
                    archive.addfile(member, payload)
                records.append({"name": name, "version": package["Version"], "file": filename,
                                "architecture": package["Architecture"], "sha256": package["SHA256"],
                                "size": size, "url": url})
                print(f"{abi}: {name} {package['Version']}", flush=True)
        compressed = archive_path.with_suffix(".tar.zst")
        subprocess.run([options.tar, "--format=gnutar", "--zstd", "-cf", str(compressed),
                        "@" + str(archive_path)], check=True)
        result["archs"][abi] = {"file": compressed.name, "sha256": digest(compressed),
                               "size": compressed.stat().st_size,
                               "unpackedSize": sum(record["size"] for record in records),
                               "entries": len(records), "pythonVersion": packages["python3.13"]["Version"],
                               "packages": records}
    metadata = options.out / "python-layers.json"
    metadata.write_text(json.dumps(result, indent=2, ensure_ascii=True) + "\n", encoding="utf-8")
    print(f"python-layers.json SHA-256: {digest(metadata)}")


if __name__ == "__main__":
    main()
