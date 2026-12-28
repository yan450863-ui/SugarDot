#!/usr/bin/env python3
"""Validate and sign an Android V2 component manifest for KitSources.verify. No upload.

    python tools/sign-android-kit.py -o release/android-kit-v2.json

The default payload is the bundled asset. An optional positional manifest may
supply a newer compatible revision. Use the normal JIAN_ECOSYSTEM_* signing
environment and a JDK. Only EngineUpdateSigner performs private-key operations.
"""
import argparse
import base64
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
import sys
import tempfile


TOOLS = Path(__file__).resolve().parent
BUNDLED = TOOLS.parent / 'app/src/main/assets/android-kit-v2.json'
LIMIT = 256 * 1024
HOSTS = {'dl.google.com', 'downloads.gradle.org', 'services.gradle.org', 'deb.debian.org',
         'mirrors.tuna.tsinghua.edu.cn', 'github.com'}
GITHUB_PREFIX = '/Commit451/android-arm-build-tools/releases/download/'
# Keep the fixed layout explicit even when the bundled asset itself is being signed.
FILES = frozenset('''
7zip.deb aapt.deb android-libaapt.deb android-libandroidfw.deb android-libart.deb
android-libbacktrace.deb android-libbase.deb android-libcutils.deb android-liblog.deb
android-libnativebridge.deb android-libnativeloader.deb android-libutils.deb
android-libziparchive.deb dexdump.deb libatomic1.deb libbsd0.deb libmd0.deb
libpng16-16t64.deb libprotobuf32t64.deb libtinyxml2-11.deb libzopfli1.deb
openjdk-21-jdk-headless.deb openjdk-21-jre-headless.deb zipalign.deb
aapt2 aidl zipalign split-select platform-36_r02.zip build-tools_r36_linux.zip
build-tools_r37_linux.zip gradle-9.8.2-bin.zip
'''.split())


def require(ok, message):
    if not ok:
        raise ValueError(message)


def unique(pairs):
    obj = dict(pairs)
    require(len(obj) == len(pairs), 'Duplicate JSON field')
    return obj


def valid_url(url):
    # Only the literal HTTPS hosts and unescaped paths used by the V2 sources.
    # No credentials, ports, encoded separators, query strings or redirects here.
    match = isinstance(url, str) and re.fullmatch(r'https://([a-z0-9.-]+)(/[a-zA-Z0-9_./~+-]+)', url)
    if not match:
        return False
    host, path = match.groups()
    return (host in HOSTS and all(p not in ('', '.', '..') for p in path[1:].split('/')) and
            (host != 'github.com' or path.startswith(GITHUB_PREFIX)))


def load_plan(path, code):
    with path.open('rb') as stream:
        raw = stream.read(LIMIT + 1)
    require(0 < len(raw) <= LIMIT, 'Invalid manifest length')
    obj = json.loads(raw.decode('utf-8'), object_pairs_hook=unique)
    require(isinstance(obj, dict) and set(obj) == {'kind', 'abi', 'revision', 'minCode', 'components'},
            'Expected an unsigned Android kit manifest')
    require(obj['kind'] == 'sugardot-android-kit-v2' and obj['abi'] == 'arm64-v8a', 'Wrong kit kind or ABI')
    rev, minimum, rows = obj['revision'], obj['minCode'], obj['components']
    require(type(rev) is int and 2 <= rev <= 99999, 'Invalid kit revision')
    require(type(minimum) is int and 1 <= minimum <= code, 'Incompatible minCode')
    require(isinstance(rows, list) and len(rows) == len(FILES), 'Expected all 32 V2 components')
    parts = {}
    for row in rows:
        require(isinstance(row, dict) and set(row) == {'file', 'size', 'sha256', 'urls'}, 'Invalid component fields')
        name, size, sha, urls = row['file'], row['size'], row['sha256'], row['urls']
        require(isinstance(name, str) and name in FILES and name not in parts, 'Unknown or duplicate component')
        require(type(size) is int and 1 <= size <= 256 << 20, 'Invalid component size: ' + name)
        require(isinstance(sha, str) and re.fullmatch('[0-9a-f]{64}', sha), 'Invalid SHA-256: ' + name)
        require(isinstance(urls, list) and 1 <= len(urls) <= 3 and all(map(valid_url, urls)),
                'Invalid component URL: ' + name)
        parts[name] = (size, sha, urls)
    require(sum(part[0] for part in parts.values()) <= 768 << 20, 'Kit exceeds 768 MiB')
    require(4 * ((len(raw) + 2) // 3) < LIMIT, 'Payload too large for the signed envelope')
    return raw, rev, parts


def checked_payload(path):
    config = (TOOLS / 'release.properties').read_text(encoding='utf-8-sig')
    codes = re.findall(r'^versionCode=([0-9]+)$', config, re.M)
    require(len(codes) == 1 and 1 <= int(codes[0]) <= 2147483647, 'Invalid release versionCode')
    code = int(codes[0])
    base = load_plan(BUNDLED, code)
    if path.samefile(BUNDLED):
        return base
    raw, rev, parts = load_plan(path, code)
    require(rev >= base[1], 'Revision predates the bundled kit')
    require(rev != base[1] or parts == base[2], 'Changed components require a newer revision')
    return raw, rev, parts


def jdk(name, *args):
    home = os.getenv('JAVA_HOME')
    tool = Path(home) / 'bin' / (name + ('.exe' if os.name == 'nt' else '')) if home else name
    # Do not echo the signing environment, command line or JDK diagnostics.
    result = subprocess.run([tool, *args], stdin=subprocess.DEVNULL, stdout=subprocess.DEVNULL,
                            stderr=subprocess.DEVNULL, timeout=60)
    require(result.returncode == 0, name + ' failed. Check the JDK, signing environment and certificate')


VERIFY = '''
import java.nio.file.*;
import java.security.Signature;
import java.security.cert.CertificateFactory;
class VerifyKit {
    public static void main(String[] args) throws Exception {
        var verifier = Signature.getInstance("SHA256withRSA");
        try (var cert = Files.newInputStream(Path.of(args[0]))) {
            verifier.initVerify(CertificateFactory.getInstance("X.509").generateCertificate(cert).getPublicKey());
        }
        verifier.update(Files.readAllBytes(Path.of(args[1])));
        if (!verifier.verify(Files.readAllBytes(Path.of(args[2])))) throw new SecurityException();
    }
}
'''


def signed_envelope(raw):
    pin = (TOOLS / 'signing-certificate.sha256').read_text(encoding='ascii').strip().lower()
    require(re.fullmatch('[0-9a-f]{64}', pin), 'Invalid pinned certificate fingerprint')
    for suffix in ('KEYSTORE', 'KEY_ALIAS', 'STORE_PASSWORD', 'KEY_PASSWORD'):
        require('JIAN_ECOSYSTEM_' + suffix in os.environ, 'Missing JIAN_ECOSYSTEM_' + suffix)
    with tempfile.TemporaryDirectory(prefix='sugar-kit-sign-') as folder:
        root = Path(folder)
        cert, payload, sig = root / 'public.der', root / 'payload', root / 'signature'
        jdk('keytool', '-exportcert', '-storetype', 'JKS', '-keystore', os.environ['JIAN_ECOSYSTEM_KEYSTORE'],
            '-alias', os.environ['JIAN_ECOSYSTEM_KEY_ALIAS'], '-storepass:env', 'JIAN_ECOSYSTEM_STORE_PASSWORD',
            '-file', cert)
        require(hashlib.sha256(cert.read_bytes()).hexdigest() == pin, 'Signing certificate differs from the APK pin')
        payload.write_bytes(raw)
        jdk('java', TOOLS / 'EngineUpdateSigner.java', payload, sig, pin)
        signature = sig.read_bytes()
        verifier = root / 'VerifyKit.java'
        verifier.write_text(VERIFY, encoding='ascii')
        jdk('java', verifier, cert, payload, sig)
        require(payload.read_bytes() == raw and sig.read_bytes() == signature, 'Signing files changed')
    envelope = {'payload': base64.b64encode(raw).decode('ascii'),
                'signature': base64.b64encode(signature).decode('ascii')}
    result = (json.dumps(envelope, separators=(',', ':')) + '\n').encode('ascii')
    require(len(result) <= LIMIT, 'Signed manifest exceeds the phone limit')
    return result


def main():
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument('manifest', type=Path, nargs='?', default=BUNDLED, help='unsigned JSON (default: bundled asset)')
    parser.add_argument('-o', '--output', type=Path, required=True, help='new release path ending in android-kit-v2.json')
    args = parser.parse_args()
    output = args.output
    require(output.name == BUNDLED.name, 'Output filename must be android-kit-v2.json')
    require(not output.exists() and not output.is_symlink(), 'Refusing to overwrite an existing file')
    raw, revision, parts = checked_payload(args.manifest)
    result = signed_envelope(raw)
    output.parent.mkdir(parents=True, exist_ok=True)
    with output.open('xb') as stream:
        stream.write(result)
    print(f'Verified Android kit revision {revision}, {len(parts)} components, {len(result)} bytes. No upload.')


if __name__ == '__main__':
    try:
        main()
    except subprocess.TimeoutExpired:
        sys.exit('sign-android-kit: JDK operation timed out')
    except (OSError, ValueError, RecursionError) as error:
        sys.exit(f'sign-android-kit: {error}')
