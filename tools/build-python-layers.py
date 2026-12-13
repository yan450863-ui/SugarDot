"""Build the ARM64 Linux v2 overlay directly from the pinned Debian archive cache."""
import argparse
import hashlib
import io
import json
import lzma
import os
from pathlib import Path, PurePosixPath
import subprocess
import tarfile
import tempfile


ABI = "arm64-v8a"
INRELEASE_SHA256 = "bfacad4ca61899ce20d4a0d439f29339f66541561b67506364efb88e27dee870"
# build-linux.ps1 prepends Git's GNU tar. Use Windows libarchive's built-in zstd and @archive.
TAR = Path(os.environ['SystemRoot']) / 'System32/tar.exe' if os.name == 'nt' else 'bsdtar'


def digest(path):
    with path.open('rb') as stream:
        return hashlib.file_digest(stream, 'sha256').hexdigest()


def verified_debs(cache, selection):
    release = cache / 'InRelease'
    if digest(release) != INRELEASE_SHA256:
        raise ValueError('Debian 发行清单校验失败')
    hashes = release.read_text(encoding='utf-8').split('SHA256:\n', 1)[1]
    sha, size, _ = next(line.split() for line in hashes.splitlines()
                        if line.endswith(' main/binary-arm64/Packages.xz'))
    index = cache / 'Packages-arm64.xz'
    if index.stat().st_size != int(size) or digest(index) != sha:
        raise ValueError('Debian ARM64 软件包索引校验失败')
    names = json.loads(selection.read_bytes())[ABI]
    if not names or len(names) != len(set(names)):
        raise ValueError('Python 依赖列表为空或重复')
    wanted = {('Package: ' + name).encode() for name in names}
    records = {}
    with lzma.open(index) as stream:
        for paragraph in stream.read().split(b'\n\n'):
            if paragraph.partition(b'\n')[0] not in wanted:
                continue
            package = dict(line.split(': ', 1) for line in paragraph.decode().splitlines()
                           if not line.startswith(' ') and ': ' in line)
            name = package['Package']
            if name in records or package['Architecture'] not in ('arm64', 'all'):
                raise ValueError(f'Debian 软件包架构或名称不匹配，{name}')
            records[name] = {'name': name, 'file': PurePosixPath(package['Filename']).name,
                             'version': package['Version'], 'architecture': package['Architecture'],
                             'size': int(package['Size']), 'sha256': package['SHA256']}
    if set(names) != records.keys():
        raise ValueError('Debian 索引缺少选定的 Python 软件包')
    return [records[name] for name in names]


def deb_data_tar(data):
    if data[:8] != b'!<arch>\n':
        raise ValueError('Debian 包头无效')
    offset = 8
    payload = None
    while offset < len(data):
        header = data[offset:offset + 60]
        if header[58:60] != b'`\n' or not header[48:58].strip().isdigit():
            raise ValueError('Debian 包的 ar 条目无效')
        name = header[:16].strip().rstrip(b'/')
        start = offset + 60
        end = start + int(header[48:58])
        offset = end + (end & 1)
        if offset > len(data):
            raise ValueError('Debian 包被截断')
        if name.startswith(b'data.tar'):
            if name != b'data.tar.xz' or payload is not None:
                raise ValueError('需要唯一的 data.tar.xz')
            payload = data[start:end]
    if payload is None:
        raise ValueError('Debian 包缺少 data.tar.xz')
    return payload


def normalized(name):
    path = PurePosixPath(name)
    if path.is_absolute() or '..' in path.parts or any(c in name for c in '\0\\\r\n'):
        raise ValueError(f'Linux 层包含无效路径 {name!r}')
    return path.as_posix()


def tar_listing(tar, path):
    return subprocess.check_output([tar, '-tf', path]).decode('utf-8').splitlines()


def append_deb(output, data, paths):
    # Never materialize Linux filenames, modes or links on NTFS. Keep GNU long names for TarExtractor.
    entries = []
    size = 0
    with tarfile.open(fileobj=io.BytesIO(deb_data_tar(data)), mode='r:xz') as source:
        for item in source:
            name = normalized(item.name)
            if name == '.' and item.isdir():
                continue
            if name == '.' or not (item.isdir() or item.issym() or item.isreg()):
                raise ValueError(f'不支持的 Python 层条目 {name}')
            if name in paths:
                if paths[name] and item.isdir():
                    continue
                raise ValueError(f'Python 层与基础层或其他软件包重名，{name}')
            if any(paths.get(parent.as_posix()) is False for parent in PurePosixPath(name).parents):
                raise ValueError(f'Python 层条目经过非目录路径，{name}')
            paths[name] = item.isdir()
            entry = tarfile.TarInfo(name)
            entry.mode = item.mode & 0o777
            entry.type = item.type
            if item.issym():
                entry.linkname = item.linkname
            if item.isreg():
                entry.size = item.size
                size += item.size
                with source.extractfile(item) as content:
                    output.addfile(entry, content)
            else:
                output.addfile(entry)
            entries.append(name + ('/' if item.isdir() else ''))
    return entries, size


def build(cache, selection, base, out, tar=TAR):
    packages = verified_debs(cache, selection)
    listing = tar_listing(tar, base)
    paths = {normalized(name): name.endswith('/') for name in listing}
    if len(paths) != len(listing) or not {'opt/node/bin/node', 'usr/bin/bash', 'usr/bin/git'} <= paths.keys():
        raise ValueError('基础层包含重名条目或缺少 Node、Bash、Git')
    out.mkdir(parents=True, exist_ok=True)
    filename = f'python-{ABI}.tar.zst'
    with tempfile.TemporaryDirectory(dir=out, prefix='.python-') as tmp:
        raw = Path(tmp) / 'python.tar'
        compressed = Path(tmp) / filename
        entries = []
        total = 0
        with tarfile.open(raw, 'w', format=tarfile.GNU_FORMAT) as output:
            for package in packages:
                data = (cache / 'arm64' / package['file']).read_bytes()
                if len(data) != package['size'] or hashlib.sha256(data).hexdigest() != package['sha256']:
                    raise ValueError(f"Debian 包校验失败，{package['file']}")
                added, size = append_deb(output, data, paths)
                entries.extend(added)
                total += size
        if not {'usr/bin/python3', 'usr/bin/python3.13', 'usr/lib/python3.13/venv/__init__.py'} <= set(entries):
            raise ValueError('Python 层缺少解释器或 venv')
        subprocess.run([tar, '--format=gnutar', '--zstd', '-cf', compressed, '@' + str(raw)], check=True)
        if tar_listing(tar, compressed) != entries:
            raise ValueError('压缩后 Python 层的 tar 列表与预展开内容不一致')
        layer = {'file': filename, 'sha256': digest(compressed), 'size': compressed.stat().st_size,
                 'unpackedSize': total, 'entries': len(entries), 'packages': packages}
        metadata = Path(tmp) / 'python-layers.json'
        metadata.write_bytes((json.dumps({'schemaVersion': 2, 'abi': ABI, **layer}, indent=2) + '\n').encode())
        for file in (compressed, metadata):
            target = out / file.name
            if not target.exists() or digest(target) != digest(file):
                file.replace(target)
    print(f"Python ARM64 已校验 {len(packages)} 个包，基础层 {len(listing)} 项，新增 {len(entries)} 项，重名 0，展开 {total} 字节")
    return layer


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--cache', type=Path, required=True)
    parser.add_argument('--selection', type=Path, default=Path(__file__).with_name('python-packages.json'))
    parser.add_argument('--out', type=Path, required=True)
    parser.add_argument('--base-archive', type=Path)
    parser.add_argument('--tar', default=TAR)
    options = parser.parse_args()
    base = options.base_archive or options.cache.parent / 'runtime-packages' / f'base-{ABI}.tar.zst'
    build(options.cache, options.selection, base, options.out, options.tar)


if __name__ == '__main__':
    main()
