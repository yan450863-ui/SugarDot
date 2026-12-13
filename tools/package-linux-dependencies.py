"""Prepare the SugarDot Linux v2 ZIP, signed APK assets and independent update index."""
import argparse
import base64
import hashlib
import json
import os
from pathlib import Path
import re
import runpy
import subprocess
import sys
import tempfile
import zipfile


TOOLS = Path(__file__).resolve().parent
ABI = 'arm64-v8a'
VERSION = 'v2'
RELEASE = '4.0.0'
PREFIX = 'linux-v2'
INDEX_FILES = ('manifest.json', 'manifest.json.sig', 'layers.json', 'download.json')
MAX_INDEX_BYTES = 96 * 1024
# Locks the pre-expanded layer, its extraction statistics and the verified Debian package set.
PYTHON_METADATA = '883d4cf9c6a56d56e62b7d2256f4734bbac7d6192e4f0cb95fb089d1558062f5'


def sha256(path):
    with path.open('rb') as stream:
        return hashlib.file_digest(stream, 'sha256').hexdigest()


def sign(payload, work):
    raw = json.dumps(payload, sort_keys=True, separators=(',', ':')).encode()
    source, signature = work / 'payload', work / 'signature'
    source.write_bytes(raw)
    java = 'java.exe' if os.name == 'nt' else 'java'
    if os.environ.get('JAVA_HOME'):
        java = Path(os.environ['JAVA_HOME']) / 'bin' / java
    fingerprint = (TOOLS / 'signing-certificate.sha256').read_text().strip().lower()
    result = subprocess.run([java, TOOLS / 'EngineUpdateSigner.java', source, signature, fingerprint],
                            stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
    if result.returncode:
        raise ValueError('Linux v2 清单签名失败，请核对项目的签名环境与固定证书')
    return (json.dumps({'payload': base64.b64encode(raw).decode(),
                        'signature': base64.b64encode(signature.read_bytes()).decode()}) + '\n').encode()


def read_upstream(runtime):
    # Use the same immutable upstream manifest and detached signature as fetch-linux-runtime.py.
    pins = runpy.run_path(str(TOOLS / 'fetch-linux-runtime.py'))
    metadata = {}
    for name, expected in [('manifest.json', pins['MANIFEST_SHA']), ('manifest.json.sig', pins['SIGNATURE_SHA'])]:
        data = (runtime / name).read_bytes()
        if hashlib.sha256(data).hexdigest() != expected:
            raise ValueError(f'上游基础层清单或签名不匹配，{name}')
        metadata[name] = data
    manifest = json.loads(metadata['manifest.json'])
    base, = [layer for layer in manifest['archs'][ABI]['layers'] if layer['name'] == 'base']
    if manifest['releaseId'] != pins['RELEASE'] or base['compression'] != 'zstd':
        raise ValueError('基础层版本或压缩格式不匹配')
    return metadata, base


def prepare_python(folder, base):
    metadata = folder / 'python-layers.json'
    archive = folder / f'python-{ABI}.tar.zst'
    if not metadata.is_file() or not archive.is_file():
        subprocess.run([sys.executable, '-B', TOOLS / 'build-python-layers.py',
                        '--cache', folder.parent / 'python-layer-build', '--base-archive', base,
                        '--out', folder], check=True)
    raw = metadata.read_bytes()
    if hashlib.sha256(raw).hexdigest() != PYTHON_METADATA:
        raise ValueError('Python v2 预展开层清单校验失败，请用已校验的 Debian 缓存重新制层')
    return json.loads(raw)


def layer_info(path, expected):
    if path.stat().st_size != expected['size'] or sha256(path) != expected['sha256']:
        raise ValueError(f'Linux 层校验失败，{path.name}')
    return {'file': path.name, **{key: expected[key] for key in ('size', 'sha256', 'unpackedSize', 'entries')}}


def write_zip(path, metadata, layers):
    with zipfile.ZipFile(path, 'x', compression=zipfile.ZIP_STORED, allowZip64=False) as archive:
        def entry(name):
            item = zipfile.ZipInfo(f'{PREFIX}/{name}', (2026, 12, 13, 0, 0, 0))
            item.create_system = 3
            item.external_attr = 0o100644 << 16
            return item
        for name, data in metadata.items():
            archive.writestr(entry(name), data)
        for source, descriptor in layers:
            digest = hashlib.sha256()
            with source.open('rb') as src, archive.open(entry(source.name), 'w') as dest:
                while chunk := src.read(1024 * 1024):
                    digest.update(chunk)
                    dest.write(chunk)
            if digest.hexdigest() != descriptor['sha256']:
                raise ValueError(f'制包期间 Linux 层发生变化，{source.name}')


def update_index(metadata):
    if metadata.keys() != set(INDEX_FILES):
        raise ValueError('Linux v2 更新清单必须恰好包含四份元数据')
    encoded = {name: base64.b64encode(metadata[name]).decode('ascii') for name in INDEX_FILES}
    data = json.dumps(encoded, separators=(',', ':')).encode('ascii')
    if len(data) > MAX_INDEX_BYTES:
        raise ValueError('linux-v2.json 超过 96 KiB')
    return data


def validate_release(release):
    if not re.fullmatch(r'(?:0|[1-9][0-9]{0,5})(?:\.(?:0|[1-9][0-9]{0,5})){2}', release):
        raise ValueError('Linux v2 release 必须为三段数字，每段最多六位且无前导零，例如 4.0.1')
    if tuple(map(int, release.split('.'))) < tuple(map(int, RELEASE.split('.'))):
        raise ValueError(f'Linux v2 release 不能低于 {RELEASE}')


def dependency_url(release, filename):
    return f'https://github.com/yan450863-ui/SugarDot/releases/download/v{release}/{filename}'


def package(options):
    if options.abi != ABI or options.version != VERSION:
        raise ValueError('仅支持 Linux v2 ARM64')
    release = getattr(options, 'release', RELEASE)
    validate_release(release)
    assets = options.engine_out / PREFIX
    if (options.engine_out / 'linux-runtime').exists() or (assets.exists() and any(assets.glob('*.tar.zst'))):
        raise ValueError('请使用不含旧 Linux 资源和大型镜像的原生引擎输出目录')
    metadata, upstream = read_upstream(options.runtime)
    base_path = options.runtime / f'base-{ABI}.tar.zst'
    base = layer_info(base_path, upstream)
    python = layer_info(options.python / f'python-{ABI}.tar.zst', prepare_python(options.python, base_path))
    common = {'version': VERSION, 'release': release, 'abi': ABI}
    options.out.mkdir(parents=True, exist_ok=True)
    output = options.out / f'DSH-Linux-Dependencies-{VERSION}-{ABI}.zip'
    with tempfile.TemporaryDirectory(dir=options.out, prefix='.linux-v2-') as temp:
        work = Path(temp)
        metadata['layers.json'] = sign({**common, 'kind': 'sugardot-linux-layers',
                                        'base': base, 'python': python}, work)
        staged = work / output.name
        write_zip(staged, metadata, [(base_path, base), (options.python / python['file'], python)])
        sha = sha256(staged)
        if output.exists() and sha256(output) != sha:
            raise ValueError('同版本 Linux 依赖包已存在且内容不同，已保留原文件')
        # The ZIP cannot contain its own digest. Bind it to the exact signed layers in the APK.
        metadata['download.json'] = sign({**common, 'kind': 'sugardot-linux-download',
            'layersSha256': hashlib.sha256(metadata['layers.json']).hexdigest(),
            'file': output.name, 'size': staged.stat().st_size, 'sha256': sha,
            'url': dependency_url(release, output.name)}, work)
        index = work / 'linux-v2.json'
        index.write_bytes(update_index(metadata))
        assets.mkdir(parents=True, exist_ok=True)
        for name, content in metadata.items():
            target = assets / name
            if not target.exists() or target.read_bytes() != content:
                with tempfile.NamedTemporaryFile(dir=assets, delete=False) as tmp:
                    tmp.write(content)
                Path(tmp.name).replace(target)
        if not output.exists():
            staged.rename(output)
        index.replace(options.out / index.name)
    print(f'{output.name}  {output.stat().st_size} bytes  SHA-256 {sha}')


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--abi', required=True)
    parser.add_argument('--version', default=VERSION)
    parser.add_argument('--release', default=RELEASE, help='Linux v2 独立发行版本，默认 %(default)s')
    for key in ('runtime', 'python', 'engine-out', 'out'):
        parser.add_argument('--' + key, type=Path, required=True)
    try:
        package(parser.parse_args())
    except (ValueError, OSError, subprocess.CalledProcessError) as error:
        raise SystemExit(f'Linux v2 制包失败，{error}') from None


if __name__ == '__main__':
    main()
