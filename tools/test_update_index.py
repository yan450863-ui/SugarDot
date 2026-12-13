import base64
import hashlib
import importlib.util
import io
import json
import os
from pathlib import Path
import secrets
import shutil
import subprocess
import sys
import tempfile
import unittest
from unittest.mock import patch
from urllib.error import HTTPError
import zipfile


def load_tool(name):
    spec = importlib.util.spec_from_file_location(name, Path(__file__).with_name(name + '.py'))
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


index = load_tool('make-update-index')
publisher = load_tool('make-engine-update')
VERSION = '0.2.2-rc.5-android-arm64-0123456789'
NATIVE = ('libnode.so', 'libdshengine.so', 'libdshnode.so')


def bundle(version, missing=None):
    data = io.BytesIO()
    with zipfile.ZipFile(data, 'w') as archive:
        archive.writestr('engine-version.txt', version + '\n')
        for path in (publisher.ENTRY, publisher.PRELOAD):
            if path != missing:
                archive.writestr(path, '"use strict"')
    return data.getvalue()


def envelope(data, signature=b'test'):
    return (json.dumps({'payload': base64.b64encode(data).decode(),
                        'signature': base64.b64encode(signature).decode()}, indent=2) + '\n').encode()


class UpdateIndexTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory(prefix='sugardot-index-test-')
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        self.apk = self.root / f'DSH-Android-Linux-4.0.0-standalone-{publisher.ARM64}-release.apk'
        self.manifest = self.root / 'sugardot-update-arm64.json'
        self.record_file = self.apk.with_suffix('.build.json')
        self.write_apk()
        self.write_metadata()
        version = VERSION[:-10] + 'abcdef0123'
        (self.root / 'engine-version.txt').write_text(version, encoding='ascii')
        (self.root / 'engine.zip').write_bytes(bundle(version))
        self.engine, _ = publisher.make_payload(self.record, self.root, 7, {'zh': '原生引擎更新'})

    def write_apk(self, version=VERSION, inner=VERSION, marker=None, libs=NATIVE, extra_abi=False, missing=None):
        data = bundle(inner, missing)
        self.base = hashlib.sha256(data).hexdigest()
        with zipfile.ZipFile(self.apk, 'w') as archive:
            for lib in libs:
                archive.writestr(f'lib/{publisher.ARM64}/{lib}', b'fixture')
            if extra_abi:
                archive.writestr('lib/x86_64/libnode.so', b'fixture')
            archive.writestr('assets/engine-version.txt', version + '\n')
            archive.writestr('assets/engine.sha256', f'{marker or self.base} *engine.zip\n')
            archive.writestr('assets/engine.zip', data)

    def write_metadata(self):
        sha = hashlib.sha256(self.apk.read_bytes()).hexdigest()
        size = self.apk.stat().st_size
        self.app = {
            'packageName': publisher.PACKAGE, 'format': 1, 'versionName': '4.0.0', 'versionCode': 118,
            'minSdk': 29, 'signerSha256': index.CERT, 'notes': {'zh': '新版本'},
            'apk': {'name': self.apk.name, 'size': size, 'sha256': sha,
                    'urls': [f'https://github.com/yan450863-ui/SugarDot/releases/download/v4.0.0/{self.apk.name}']},
        }
        self.record = {
            'published': True, 'source': {'dirty': False}, 'buildType': 'release',
            'abi': publisher.ARM64, 'applicationId': publisher.PACKAGE, 'versionName': '4.0.0', 'versionCode': 118,
            'signingCertificateSha256': index.CERT, 'engineRuntime': publisher.ENGINE_RUNTIME,
            'engineSha256': self.base.upper(), 'apk': {'file': self.apk.name, 'bytes': size, 'sha256': sha.upper()},
        }
        self.manifest.write_text(json.dumps(self.app, ensure_ascii=False), encoding='utf-8')
        self.record_file.write_text(json.dumps(self.record), encoding='utf-8-sig')

    def host(self):
        with patch.object(index, 'get', return_value=self.manifest.read_bytes()) as get:
            result = index.checked_app(self.root)
            get.assert_called_once_with('https://github.com/yan450863-ui/SugarDot/releases/latest/download/sugardot-update-arm64.json')
            return result

    def test_real_publisher_payload_preserves_paths_host_and_exact_envelope(self):
        payload = json.dumps(self.engine, ensure_ascii=False, indent=2).encode()
        raw = envelope(payload)
        host = self.host()
        self.assertEqual((self.app, self.apk, self.base), host)
        with patch.object(index, 'get', return_value=raw) as get, patch.object(index, 'verify_engine_signature') as verify:
            self.assertEqual(raw, index.engine_index(*host).encode())
            get.assert_called_once_with('https://raw.githubusercontent.com/yan450863-ui/SugarDot/main/updates/sugardot-engine-arm64-v8a.json')
            verify.assert_called_once_with(self.apk, payload, b'test')

    def test_requires_matching_clean_published_native_build_record(self):
        for key, value in (('engineRuntime', 'linux-node24-v1'), ('engineRuntime', None), ('engineSha256', '0' * 64),
                           ('engineSha256', None), ('published', 'false'), ('source', {'dirty': True}),
                           ('source', {}), ('buildType', 'debug'), ('versionCode', 118.0), ('versionCode', 117),
                           ('abi', 'x86_64'), ('applicationId', publisher.PACKAGE + '.enginecheck'),
                           ('signingCertificateSha256', '0' * 64)):
            record = {**self.record, key: value}
            if value is None:
                del record[key]
            self.record_file.write_text(json.dumps(record), encoding='utf-8')
            with self.subTest(key=key, value=value), self.assertRaises(ValueError):
                self.host()

    def test_rejects_stale_latest_and_modified_local_apk(self):
        with patch.object(index, 'get', return_value=b'{}'), self.assertRaises(ValueError):
            index.checked_app(self.root)
        with self.apk.open('ab') as output:
            output.write(b'changed')
        with self.assertRaises(ValueError):
            self.host()

    def test_app_manifest_stays_format_one_and_uses_the_stable_asset(self):
        for change in ({'format': 2}, {'format': True}, {'versionCode': 118.0}, {'minSdk': 0},
                       {'signerSha256': '0' * 64}, {'apk': {**self.app['apk'], 'urls': ['https://other.invalid/']}}):
            self.manifest.write_text(json.dumps({**self.app, **change}), encoding='utf-8')
            with self.subTest(change=change), self.assertRaises(ValueError):
                self.host()

    def test_rechecks_apk_runtime_versions_and_digest_even_if_apk_hashes_agree(self):
        linux = VERSION.replace('android', 'linux')
        for changes in ({'libs': ('libdshlinux.so',)}, {'libs': NATIVE[:-1]}, {'extra_abi': True},
                        {'missing': publisher.ENTRY}, {'missing': publisher.PRELOAD},
                        {'version': linux, 'inner': linux}, {'inner': linux}, {'marker': 'c' * 64},
                        {'version': VERSION.replace('arm64', 'x64')}):
            self.write_apk(**changes)
            self.write_metadata()
            with self.subTest(changes=changes), self.assertRaises(ValueError):
                self.host()
        self.write_apk(libs=NATIVE + ('libdshlinux.so',))
        self.write_metadata()
        self.assertEqual(self.base, self.host()[2])

    def test_only_direct_official_404_means_no_engine(self):
        host = self.host()
        with patch.object(index, 'get', side_effect=HTTPError(index.ENGINE, 404, 'missing', {}, None)):
            self.assertIsNone(index.engine_index(*host))
        for error in (HTTPError(index.ENGINE, 503, 'busy', {}, None), TimeoutError(),
                      HTTPError('https://other.invalid/', 404, 'redirect', {}, None)):
            with patch.object(index, 'get', side_effect=error), self.assertRaises(type(error)):
                index.engine_index(*host)

    def test_refuses_incompatible_engine_instead_of_wrapping_it_or_returning_null(self):
        host = self.host()
        for key, value in (('format', 1), ('format', 2.0), ('runtime', None), ('runtime', 'linux-node24-v1'),
                           ('version', VERSION.replace('android', 'linux')), ('version', VERSION[:-1]),
                           ('version', VERSION.replace('arm64', 'x64')), ('abi', 'x86_64'), ('packageName', 'other'),
                           ('hostVersionCode', 117), ('hostVersionCode', '118'), ('baseEngineSha256', 'a' * 64),
                           ('baseEngineSha256', None), ('sha256', self.base), ('sha256', 'A' * 64), ('sha256', 'bad'),
                           ('size', True), ('size', 0), ('size', 128 * 1024 * 1024 + 1), ('revision', 0),
                           ('revision', 2**63), ('revision', 8), ('notes', []), ('url', 'https://other.invalid/'),
                           ('url', self.engine['url'] + '?release=1')):
            engine = {**self.engine, key: value}
            if value is None:
                del engine[key]
            raw = envelope(json.dumps(engine).encode())
            with self.subTest(key=key, value=value), patch.object(index, 'get', return_value=raw), \
                    patch.object(index, 'verify_engine_signature') as verify:
                with self.assertRaises(ValueError):
                    index.engine_index(*host)
                verify.assert_not_called()

    def test_malformed_or_ambiguous_documents_fail_closed(self):
        host = self.host()
        duplicate = b'{"runtime":"linux",' + json.dumps(self.engine).encode()[1:]
        for raw in (b'{}', b'[]', b'{"payload":"xx!","signature":"YQ=="}', envelope(b'{}', b''),
                    envelope(duplicate), envelope(b'[]'), envelope(b'\xff')):
            with self.subTest(raw=raw[:28]), patch.object(index, 'get', return_value=raw), self.assertRaises(ValueError):
                index.engine_index(*host)

    def test_signature_roundtrip_with_temporary_apk_signer_and_tampered_payload(self):
        # No network or release credentials. Use the actual Java signing and verification paths.
        java_home = os.getenv('JAVA_HOME')

        def tool(name):
            cmd = str(Path(java_home) / 'bin' / name) if java_home else name
            return shutil.which(cmd)

        if not all(tool(name) for name in ('java', 'keytool', 'jarsigner')):
            self.skipTest('JDK required for signing integration')
        store = self.root / 'test.jks'
        password = secrets.token_urlsafe(18)
        env = {'JIAN_ECOSYSTEM_KEYSTORE': str(store), 'JIAN_ECOSYSTEM_STORE_PASSWORD': password,
               'JIAN_ECOSYSTEM_KEY_ALIAS': 'test', 'JIAN_ECOSYSTEM_KEY_PASSWORD': password}

        def run(name, *args):
            return subprocess.run([tool(name), *args], check=True, capture_output=True).stdout

        with patch.dict(os.environ, env):
            keys = ['-keystore', store, '-storepass:env', 'JIAN_ECOSYSTEM_STORE_PASSWORD']
            run('keytool', '-genkeypair', *keys, '-alias', 'test', '-keyalg', 'RSA', '-keysize', '2048',
                '-storetype', 'JKS', '-keypass:env', 'JIAN_ECOSYSTEM_KEY_PASSWORD', '-dname', 'CN=Index Test', '-validity', '1')
            cert = run('keytool', '-exportcert', *keys, '-alias', 'test')
            run('jarsigner', *keys, self.apk, 'test')
            fingerprint = hashlib.sha256(cert).hexdigest()
            data, sig = self.root / 'payload', self.root / 'signature'
            data.write_bytes(json.dumps(self.engine, ensure_ascii=False).encode())
            run('java', index.TOOLS / 'EngineUpdateSigner.java', data, sig, fingerprint)
            raw = envelope(data.read_bytes(), sig.read_bytes())
            output = self.root / 'sugardot.json'
            with patch.object(index, 'CERT', fingerprint), patch.object(sys, 'argv', ['index', str(self.root), '-o', str(output)]):
                self.write_metadata()
                with patch.object(index, 'get', side_effect=[self.manifest.read_bytes(), raw]):
                    index.main()
                signed = json.loads(output.read_bytes())
                payload = base64.b64decode(signed['payload'])
                index.verify_engine_signature(self.apk, payload, base64.b64decode(signed['signature']))
                outer = json.loads(payload)
                self.assertEqual('sugardot-release-v1', outer['kind'])
                self.assertEqual(7 * 86400, outer['expiresAt'] - outer['issuedAt'])
                self.assertEqual(self.app, outer['app'])
                self.assertEqual(raw, outer['engine'].encode())
                modified = envelope(json.dumps({**self.engine, 'notes': {'zh': 'modified'}}).encode(), sig.read_bytes())
                host = self.host()
                with patch.object(index, 'get', return_value=modified), self.assertRaises(subprocess.CalledProcessError):
                    index.engine_index(*host)
            with patch.object(index, 'CERT', '0' * 64), self.assertRaises(subprocess.CalledProcessError):
                index.verify_engine_signature(self.apk, data.read_bytes(), sig.read_bytes())


if __name__ == '__main__':
    unittest.main()
