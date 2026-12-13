"""Install the pinned Android Node and Magpie Bun runtimes."""
import argparse
import hashlib
from pathlib import Path
import shutil
import tarfile
import urllib.request
import zipfile

TAG = 'native-node24.22.1-c5b68634a6'
SHA = '0296ea617f56333bde16bf152806ac624605dd18142fb92b94f7f196723cde76'
LIBS = ('libnode.so', 'libdshengine.so', 'libdshnode.so', 'libc++_shared.so',
        'libdsh_pty.so', 'libdsh_flock.so', 'librg.so')
BUN_TAG = 'bun-v1.4.2'
BUN_TARGET = 'bun-linux-aarch64-android'
BUN_ZIP_SHA = 'a1c7e2983f1bb65146beb256a4d72449f23042412bc2cf278aa6397ba27e0274'
BUN_SHA = 'f2970336bfccf36e4e8a408b25c627122f210e941672f184198c31f4dbd377a0'


def digest(path):
    with path.open('rb') as stream:
        return hashlib.file_digest(stream, 'sha256').hexdigest()


def cache_archive(archive, url, expected):
    if archive.is_file():
        if digest(archive) != expected:
            raise ValueError(f'Cached archive fingerprint mismatch: {archive}')
        return
    archive.parent.mkdir(parents=True, exist_ok=True)
    temp = archive.with_suffix('.part')
    try:
        with urllib.request.urlopen(url, timeout=120) as src, temp.open('wb') as out:
            shutil.copyfileobj(src, out)
        if digest(temp) != expected:
            raise ValueError(f'Download fingerprint mismatch: {archive.name}')
        temp.replace(archive)
    finally:
        temp.unlink(missing_ok=True)


def install_bun(downloads, destination):
    archive = downloads / f'{BUN_TAG}-linux-aarch64-android.zip'
    url = f'https://github.com/oven-sh/bun/releases/download/{BUN_TAG}/{BUN_TARGET}.zip'
    cache_archive(archive, url, BUN_ZIP_SHA)
    path = destination / 'libbun.so'
    if path.is_file() and digest(path) == BUN_SHA:
        return
    temp = path.with_suffix('.part')
    try:
        with zipfile.ZipFile(archive) as bundle, bundle.open(f'{BUN_TARGET}/bun') as src, temp.open('wb') as out:
            shutil.copyfileobj(src, out)
        if digest(temp) != BUN_SHA:
            raise ValueError('Android Bun executable fingerprint mismatch')
        temp.chmod(0o755)
        temp.replace(path)
    finally:
        temp.unlink(missing_ok=True)


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument('toolchains', type=Path)
    parser.add_argument('destination', type=Path)
    args = parser.parse_args()
    downloads = args.toolchains / 'downloads'
    archive = downloads / f'{TAG}.tar.gz'
    cache_archive(archive, f'https://github.com/jackwener/DSH-Android/releases/download/{TAG}/{archive.name}', SHA)
    with tarfile.open(archive, 'r:gz') as tar:
        hashes = dict(reversed(row.split()) for row in tar.extractfile('SHA256SUMS').read().decode().splitlines())
        for lib in LIBS:
            entry = 'arm64-v8a/' + lib
            path = args.destination / lib
            if path.exists() and digest(path) == hashes[entry]:
                continue
            with tar.extractfile(entry) as src, path.open('wb') as dst:
                shutil.copyfileobj(src, dst)
            if digest(path) != hashes[entry]:
                raise ValueError(f'Native library mismatch: {lib}')
    install_bun(downloads, args.destination)
    print('Verified', TAG, len(LIBS), 'libraries and', BUN_TAG)


if __name__ == '__main__':
    main()
