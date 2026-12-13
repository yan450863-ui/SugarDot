#!/usr/bin/env python3
"""Build a short-lived signed copy of the current SugarDot indexes. No upload."""
import argparse
import base64
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
import tempfile
import time
from urllib.error import HTTPError
from urllib.request import Request, urlopen

TOOLS = Path(__file__).resolve().parent
CERT = (TOOLS / 'signing-certificate.sha256').read_text().strip().lower()
RELEASES = 'https://github.com/yan450863-ui/SugarDot/releases'
ENGINE = 'https://raw.githubusercontent.com/yan450863-ui/SugarDot/main/updates/sugardot-engine-arm64-v8a.json'
LIMIT = 256 * 1024


def get(url):
    req = Request(url, headers={'User-Agent': 'SugarDot-update-index', 'Cache-Control': 'no-cache'})
    with urlopen(req, timeout=30) as response:
        data = response.read(LIMIT + 1)
        if response.status != 200 or not response.url.startswith('https://') or len(data) > LIMIT:
            raise ValueError('Invalid update document')
        return data


def checked_app(root):
    name = 'sugardot-update-arm64.json'
    raw = (root / name).read_bytes()
    if get(f'{RELEASES}/latest/download/{name}') != raw:
        raise ValueError('Release folder does not match GitHub latest')
    app = json.loads(raw)
    version = app['versionName']
    if not re.fullmatch(r'[0-9]+(?:\.[0-9]+){1,3}', version):
        raise ValueError('Expected stable version')
    apk = root / f'DSH-Android-Linux-{version}-standalone-arm64-v8a-release.apk'
    record = json.loads(apk.with_suffix('.build.json').read_text(encoding='utf-8-sig'))
    if (not record['published'] or record['source']['dirty'] or record['buildType'] != 'release'
            or record['abi'] != 'arm64-v8a' or app['format'] != 1 or record['versionName'] != version
            or record['applicationId'] != app['packageName'] or app['packageName'] != 'io.github.jackwener.dsh.linux.standalone'
            or record['versionCode'] != app['versionCode'] or record['signingCertificateSha256'] != CERT
            or app['signerSha256'] != CERT or record['apk']['file'] != apk.name):
        raise ValueError('Expected official published SugarDot ARM64 build')
    with apk.open('rb') as stream:
        sha = hashlib.file_digest(stream, 'sha256').hexdigest()
    if (app['apk'] != {'name': apk.name, 'size': apk.stat().st_size, 'sha256': sha,
                       'urls': [f'{RELEASES}/download/v{version}/{apk.name}']}
            or record['apk']['sha256'].lower() != sha or record['apk']['bytes'] != apk.stat().st_size):
        raise ValueError('APK, build record and manifest disagree')
    return app


def engine_index():
    try:
        raw = get(ENGINE)
    except HTTPError as exc:
        if exc.code == 404 and exc.url == ENGINE:
            return None
        raise
    # Keep the independent signature intact. The phone also verifies it against its APK certificate.
    envelope = json.loads(raw)
    for field in ('payload', 'signature'):
        if not base64.b64decode(envelope[field], validate=True):
            raise ValueError('Incomplete engine document')
    return raw.decode('utf-8')


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('release', type=Path, help='verified release folder with APK, build record and manifest')
    parser.add_argument('-o', '--output', required=True, type=Path)
    args = parser.parse_args()
    app = checked_app(args.release)
    engine = engine_index()
    issued = int(time.time())
    payload = {'kind': 'sugardot-release-v1', 'issuedAt': issued, 'expiresAt': issued + 7 * 86400,
               'app': app, 'engine': engine}
    data = json.dumps(payload, ensure_ascii=False, separators=(',', ':')).encode()
    java = str(Path(os.environ['JAVA_HOME']) / 'bin' / 'java') if os.getenv('JAVA_HOME') else 'java'
    with tempfile.TemporaryDirectory(prefix='sugardot-index-') as folder:
        source, signature = Path(folder) / 'payload', Path(folder) / 'signature'
        source.write_bytes(data)
        subprocess.run([java, str(TOOLS / 'EngineUpdateSigner.java'), str(source), str(signature), CERT], check=True)
        result = json.dumps({'payload': base64.b64encode(data).decode(),
                            'signature': base64.b64encode(signature.read_bytes()).decode()}) + '\n'
    if len(result) > LIMIT:
        raise ValueError('Signed index exceeds the app limit')
    args.output.parent.mkdir(parents=True, exist_ok=True)
    with args.output.open('x', encoding='utf-8', newline='\n') as output:
        output.write(result)
    print(f"{app['versionName']} ({app['versionCode']}), {len(result)} bytes, expires {payload['expiresAt']}. No upload.")


if __name__ == '__main__':
    main()
