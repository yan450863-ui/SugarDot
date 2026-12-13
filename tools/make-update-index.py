#!/usr/bin/env python3
"""Build a short-lived signed copy of the current SugarDot indexes. No upload."""
import argparse
import base64
import hashlib
import io
import json
import os
from pathlib import Path
import re
import runpy
import subprocess
import tempfile
import time
import zipfile
from urllib.error import HTTPError
from urllib.request import Request, urlopen

TOOLS = Path(__file__).resolve().parent
PUBLISHER = runpy.run_path(str(TOOLS / 'make-engine-update.py'))
CERT = (TOOLS / 'signing-certificate.sha256').read_text().strip().lower()
RELEASES = 'https://github.com/yan450863-ui/SugarDot/releases'
PACKAGE = PUBLISHER['PACKAGE']
ABI = PUBLISHER['ARM64']
RUNTIME = PUBLISHER['ENGINE_RUNTIME']
ENGINE_VERSION = PUBLISHER['ENGINE_VERSION']
ENGINE = f'https://raw.githubusercontent.com/yan450863-ui/SugarDot/main/updates/sugardot-engine-{ABI}.json'
LIMIT = 256 * 1024
MAX_ARCHIVE = PUBLISHER['MAX_ARCHIVE']
MAX_LONG = PUBLISHER['MAX_LONG']


def java_tool():
    return str(Path(os.environ['JAVA_HOME']) / 'bin' / 'java') if os.getenv('JAVA_HOME') else 'java'


def json_object(text):
    def unique(pairs):
        obj = dict(pairs)
        if len(obj) != len(pairs):
            raise ValueError('Duplicate update field')
        return obj

    obj = json.loads(text, object_pairs_hook=unique)
    if not isinstance(obj, dict):
        raise ValueError('Expected an update object')
    return obj


def positive(value, maximum=MAX_LONG):
    return type(value) is int and 0 < value <= maximum


def get(url):
    req = Request(url, headers={'User-Agent': 'SugarDot-update-index', 'Cache-Control': 'no-cache'})
    with urlopen(req, timeout=30) as response:
        data = response.read(LIMIT + 1)
        if response.status != 200 or not response.url.startswith('https://') or len(data) > LIMIT:
            raise ValueError('Invalid update document')
        return data


def checked_bundle(apk, record):
    def read(archive, name, limit):
        entries = [entry for entry in archive.infolist() if entry.filename == name]
        if len(entries) != 1 or not 0 < entries[0].file_size <= limit:
            raise ValueError(f'Expected one valid {name}')
        return archive.read(entries[0])

    with zipfile.ZipFile(apk) as archive:
        # The optional Linux launcher is not an identifier for the app's Node runtime.
        libraries = [item.filename for item in archive.infolist()
                     if item.filename.startswith('lib/') and item.filename.endswith('.so') and item.file_size]
        if (any(not name.startswith(f'lib/{ABI}/') for name in libraries) or
                any(libraries.count(f'lib/{ABI}/{lib}') != 1 for lib in ('libnode.so', 'libdshengine.so', 'libdshnode.so'))):
            raise ValueError('Expected the Android ARM64 Node runtime in the APK')
        version = read(archive, 'assets/engine-version.txt', 128).decode('ascii').strip()
        if not ENGINE_VERSION.fullmatch(version):
            raise ValueError('Expected an Android ARM64 engine version')
        marker = read(archive, 'assets/engine.sha256', 256).decode('ascii').strip().partition(' ')[0].lower()
        bundle = read(archive, 'assets/engine.zip', MAX_ARCHIVE)
    digest = hashlib.sha256(bundle).hexdigest()
    if digest != marker or digest != record['engineSha256'].lower():
        raise ValueError('Built-in engine, checksum marker and build record disagree')
    with zipfile.ZipFile(io.BytesIO(bundle)) as engine:
        PUBLISHER['check_launch_files'](engine)
        if read(engine, 'engine-version.txt', 128).decode('ascii').strip() != version:
            raise ValueError('Built-in engine version differs from APK assets')
    return digest


def checked_app(root):
    name = 'sugardot-update-arm64.json'
    raw = (root / name).read_bytes()
    if get(f'{RELEASES}/latest/download/{name}') != raw:
        raise ValueError('Release folder does not match GitHub latest')
    app = json_object(raw.decode('utf-8'))
    version = app.get('versionName')
    if not isinstance(version, str) or not re.fullmatch(r'[0-9]+(?:\.[0-9]+){1,3}', version):
        raise ValueError('Expected stable version')
    # The public filename and application ID are stable across the native migration.
    apk = root / f'DSH-Android-Linux-{version}-standalone-{ABI}-release.apk'
    record = json_object(apk.with_suffix('.build.json').read_text(encoding='utf-8-sig'))
    if (type(app.get('format')) is not int or app['format'] != 1 or not positive(app.get('minSdk'), 1000)
            or app.get('packageName') != PACKAGE or not positive(app.get('versionCode'))
            or app.get('signerSha256') != CERT):
        raise ValueError('Expected official SugarDot app manifest')
    if (record.get('published') is not True or not isinstance(record.get('source'), dict)
            or record['source'].get('dirty') is not False or record.get('buildType') != 'release'
            or record.get('abi') != ABI or record.get('engineRuntime') != RUNTIME
            or not isinstance(record.get('engineSha256'), str) or record.get('versionName') != version
            or record.get('applicationId') != PACKAGE or not positive(record.get('versionCode'))
            or record['versionCode'] != app['versionCode'] or record.get('signingCertificateSha256') != CERT
            or not isinstance(record.get('apk'), dict) or record['apk'].get('file') != apk.name):
        raise ValueError('Expected official published SugarDot ARM64 build')
    with apk.open('rb') as stream:
        sha = hashlib.file_digest(stream, 'sha256').hexdigest()
    size = apk.stat().st_size
    if (app.get('apk') != {'name': apk.name, 'size': size, 'sha256': sha,
                           'urls': [f'{RELEASES}/download/v{version}/{apk.name}']}
            or not positive(app['apk']['size'], 2**31 - 1) or not positive(record['apk'].get('bytes'))
            or str(record['apk'].get('sha256')).lower() != sha or record['apk']['bytes'] != size):
        raise ValueError('APK, build record and manifest disagree')
    return app, apk, checked_bundle(apk, record)


def verify_engine_signature(apk, payload, signature):
    # The official APK carries v1/v2/v3 signatures. Use the JDK already required for
    # publishing to verify the signed checksum entry and obtain its pinned public key.
    verifier = '''
import java.io.OutputStream;
import java.nio.file.*;
import java.security.*;
import java.util.HexFormat;
import java.util.jar.JarFile;

class VerifyEngineIndex {
    public static void main(String[] args) throws Exception {
        try (var apk = new JarFile(args[0], true)) {
            var entry = apk.getJarEntry("assets/engine.sha256");
            try (var in = apk.getInputStream(entry)) { in.transferTo(OutputStream.nullOutputStream()); }
            var signers = entry.getCodeSigners();
            if (signers == null || signers.length != 1) throw new SecurityException("Unsigned or multi-signer APK");
            var cert = signers[0].getSignerCertPath().getCertificates().getFirst();
            var sha = MessageDigest.getInstance("SHA-256").digest(cert.getEncoded());
            if (!HexFormat.of().formatHex(sha).equals(args[1])) throw new SecurityException("Unexpected APK signer");
            var check = Signature.getInstance("SHA256withRSA");
            check.initVerify(cert);
            check.update(Files.readAllBytes(Path.of(args[2])));
            if (!check.verify(Files.readAllBytes(Path.of(args[3])))) throw new SecurityException("Bad engine signature");
        }
    }
}
'''
    with tempfile.TemporaryDirectory(prefix='sugardot-verify-') as folder:
        source = Path(folder) / 'VerifyEngineIndex.java'
        data, sig = Path(folder) / 'payload', Path(folder) / 'signature'
        source.write_text(verifier, encoding='ascii')
        data.write_bytes(payload)
        sig.write_bytes(signature)
        subprocess.run([java_tool(), source, apk, CERT, data, sig], check=True)


def engine_index(app, apk, base_sha):
    try:
        raw = get(ENGINE)
    except HTTPError as exc:
        if exc.code == 404 and exc.url == ENGINE:
            return None
        raise
    text = raw.decode('utf-8')
    envelope = json_object(text)
    if not all(isinstance(envelope.get(k), str) and envelope[k] for k in ('payload', 'signature')):
        raise ValueError('Incomplete engine document')
    payload = base64.b64decode(envelope['payload'], validate=True)
    signature = base64.b64decode(envelope['signature'], validate=True)
    engine = json_object(payload.decode('utf-8'))
    version = engine.get('version')
    if (type(engine.get('format')) is not int or engine['format'] != 2 or engine.get('runtime') != RUNTIME
            or not isinstance(version, str) or not ENGINE_VERSION.fullmatch(version)
            or engine.get('abi') != ABI or engine.get('packageName') != app['packageName']
            or not positive(engine.get('hostVersionCode')) or engine['hostVersionCode'] != app['versionCode']
            or engine.get('baseEngineSha256') != base_sha):
        raise ValueError('Independent engine does not match the native ARM64 release')
    revision = engine.get('revision')
    sha = engine.get('sha256')
    if (not positive(revision) or not positive(engine.get('size'), MAX_ARCHIVE)
            or not isinstance(sha, str) or not re.fullmatch('[0-9a-f]{64}', sha) or sha == base_sha):
        raise ValueError('Invalid independent engine revision, size or digest')
    url = f'{RELEASES}/download/agent-engine-{revision}/SugarDot-Agent-{revision}-{ABI}.zip'
    if engine.get('url') != url:
        raise ValueError('Unexpected independent engine source')
    notes = engine.get('notes', {})
    if not isinstance(notes, dict) or not all(isinstance(note, str) for note in notes.values()):
        raise ValueError('Invalid engine notes')
    verify_engine_signature(apk, payload, signature)
    return text  # Preserve the exact inner envelope, including its whitespace and signature.


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('release', type=Path, help='verified release folder with APK, build record and manifest')
    parser.add_argument('-o', '--output', required=True, type=Path)
    args = parser.parse_args()
    app, apk, base_sha = checked_app(args.release)
    engine = engine_index(app, apk, base_sha)
    issued = int(time.time())
    payload = {'kind': 'sugardot-release-v1', 'issuedAt': issued, 'expiresAt': issued + 7 * 86400,
               'app': app, 'engine': engine}
    data = json.dumps(payload, ensure_ascii=False, separators=(',', ':')).encode()
    with tempfile.TemporaryDirectory(prefix='sugardot-index-') as folder:
        source, signature = Path(folder) / 'payload', Path(folder) / 'signature'
        source.write_bytes(data)
        subprocess.run([java_tool(), TOOLS / 'EngineUpdateSigner.java', source, signature, CERT], check=True)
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
