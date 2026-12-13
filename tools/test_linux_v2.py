import base64
import hashlib
import io
import json
import runpy
import tarfile
import tempfile
import unittest
import zipfile
from pathlib import Path
from types import SimpleNamespace
from unittest.mock import patch


builder = runpy.run_path(str(Path(__file__).with_name('build-python-layers.py')))
publisher = runpy.run_path(str(Path(__file__).with_name('package-linux-dependencies.py')))


def deb(path, kind=tarfile.REGTYPE):
    buf = io.BytesIO()
    with tarfile.open(fileobj=buf, mode='w:xz') as archive:
        item = tarfile.TarInfo(path)
        item.type = kind
        item.mode = 0o755
        if kind == tarfile.REGTYPE:
            item.size = 4
        archive.addfile(item, io.BytesIO(b'test'))
    data = buf.getvalue()
    return b'!<arch>\n' + b'data.tar.xz'.ljust(48) + str(len(data)).encode().ljust(10) + b'`\n' + data


class LinuxV2PackagingTest(unittest.TestCase):
    def test_debian_data_is_expanded_with_mode_and_no_deb_file(self):
        buf = io.BytesIO()
        with tarfile.open(fileobj=buf, mode='w') as output:
            names, size = builder['append_deb'](output, deb('./usr/bin/python3.13'), {})
        self.assertEqual((['usr/bin/python3.13'], 4), (names, size))
        with tarfile.open(fileobj=io.BytesIO(buf.getvalue())) as archive:
            self.assertEqual(names, archive.getnames())
            self.assertEqual(0o755, archive.getmember(names[0]).mode)
            self.assertEqual(b'test', archive.extractfile(names[0]).read())

    def test_rejects_wrong_ar_member_and_truncation(self):
        data = deb('ok')
        for bad in (b'not ar', data[:-1], data.replace(b'data.tar.xz', b'data.tar.gz'), data + data[8:]):
            with self.assertRaises(ValueError):
                builder['deb_data_tar'](bad)

    def test_rejects_overlaps_link_parents_traversal_and_hardlinks(self):
        for path, kind in (('usr/bin/git', tarfile.REGTYPE), ('bin/python', tarfile.REGTYPE),
                           ('../test', tarfile.REGTYPE), ('/tmp/abs', tarfile.REGTYPE), ('hard', tarfile.LNKTYPE)):
            with self.subTest(path=path), tarfile.open(fileobj=io.BytesIO(), mode='w') as output:
                with self.assertRaises(ValueError):
                    builder['append_deb'](output, deb(path, kind), {'usr/bin/git': False, 'bin': False})

    def test_only_directories_may_repeat(self):
        with tarfile.open(fileobj=io.BytesIO(), mode='w') as output:
            paths = {'usr': True}
            self.assertEqual(([], 0), builder['append_deb'](output, deb('./usr/', tarfile.DIRTYPE), paths))
            builder['append_deb'](output, deb('usr/test'), paths)
            with self.assertRaises(ValueError):
                builder['append_deb'](output, deb('usr/test'), paths)

    def test_refuses_v1_and_unsupported_abi_before_signing(self):
        for abi, version in ((publisher['ABI'], 'v1'), ('x86_64', 'v2')):
            with self.assertRaises(ValueError):
                publisher['package'](SimpleNamespace(abi=abi, version=version))

    def test_reproducible_zip_contains_only_v2_and_refuses_changed_layer(self):
        with tempfile.TemporaryDirectory() as tmp:
            base = Path(tmp) / 'base.tar.zst'
            base.write_bytes(b'base')
            metadata = {'layers.json': b'signed'}
            layers = [(base, {'sha256': hashlib.sha256(b'base').hexdigest()})]
            one, two = Path(tmp) / 'one.zip', Path(tmp) / 'two.zip'
            for target in (one, two):
                publisher['write_zip'](target, metadata, layers)
            self.assertEqual(one.read_bytes(), two.read_bytes())
            with zipfile.ZipFile(one) as archive:
                self.assertEqual(['linux-v2/layers.json', 'linux-v2/base.tar.zst'], archive.namelist())
                self.assertIsNone(archive.testzip())
            base.write_bytes(b'bad!')
            with self.assertRaises(ValueError):
                publisher['write_zip'](Path(tmp) / 'changed.zip', metadata, layers)

    def test_update_index_has_four_raw_base64_files_and_is_compact(self):
        metadata = {'manifest.json': b'{}\r\n', 'manifest.json.sig': b'\xfb\xff',
                    'layers.json': b'signed layers\n', 'download.json': b'signed download\n'}
        data = publisher['update_index'](metadata)
        document = json.loads(data)
        self.assertEqual(set(metadata), set(document))
        self.assertEqual(metadata, {name: base64.b64decode(value, validate=True)
                                    for name, value in document.items()})
        self.assertEqual(data, json.dumps(document, separators=(',', ':')).encode('ascii'))
        self.assertLessEqual(len(data), 96 * 1024)

    def test_update_index_rejects_missing_extra_or_oversized_files(self):
        names = publisher['INDEX_FILES']
        with self.assertRaises(ValueError):
            publisher['update_index']({name: b'x' for name in names[:-1]})
        with self.assertRaises(ValueError):
            publisher['update_index']({**{name: b'x' for name in names}, 'extra': b'x'})
        metadata = dict.fromkeys(names, b'x')
        metadata['manifest.json'] = b'x' * (72 * 1024 - 75)
        self.assertLessEqual(len(publisher['update_index'](metadata)), 96 * 1024)
        metadata['manifest.json'] = b'x' * (72 * 1024)
        with self.assertRaisesRegex(ValueError, '96 KiB'):
            publisher['update_index'](metadata)

    def test_rejects_incompatible_release(self):
        for release in ('v4.0.1', '4.0', '4.0.1-rc1', '4.0.1.2', '04.0.1', '3.9.9', '4.1000000.1'):
            with self.subTest(release=release), self.assertRaises(ValueError):
                publisher['validate_release'](release)

    def test_package_indexes_exact_assets_and_binds_release_to_zip(self):
        abi = publisher['ABI']
        filename = f'DSH-Linux-Dependencies-v2-{abi}.zip'
        descriptor = {'size': 4, 'sha256': hashlib.sha256(b'test').hexdigest(), 'entries': 1, 'unpackedSize': 4}
        upstream = {'manifest.json': b'{}\n', 'manifest.json.sig': b'upstream'}
        for release, arguments in [('4.0.0', []), ('4.0.1', ['--release', '4.0.1'])]:
            with self.subTest(release=release), tempfile.TemporaryDirectory() as tmp:
                root = Path(tmp)
                for layer in ('base', 'python'):
                    (root / f'{layer}-{abi}.tar.zst').write_bytes(b'test')
                command = ['package', '--abi', abi, '--runtime', tmp, '--python', tmp,
                           '--engine-out', str(root / 'engine'), '--out', str(root / 'out'), *arguments]
                with patch('sys.argv', command), patch.dict(publisher['main'].__globals__,
                        read_upstream=lambda runtime: (upstream.copy(), descriptor),
                        prepare_python=lambda folder, base: descriptor,
                        sign=lambda payload, work: json.dumps(payload).encode() + b'\n'):
                    publisher['main']()
                assets = root / 'engine/linux-v2'
                index = json.loads((root / 'out/linux-v2.json').read_bytes())
                files = {name: base64.b64decode(data, validate=True) for name, data in index.items()}
                self.assertEqual(files, {path.name: path.read_bytes() for path in assets.iterdir()})
                download = json.loads(files['download.json'])
                self.assertEqual(release, json.loads(files['layers.json'])['release'])
                self.assertEqual(release, download['release'])
                self.assertEqual(filename, download['file'])
                self.assertEqual(f'https://github.com/yan450863-ui/SugarDot/releases/download/v{release}/{filename}',
                                 download['url'])
                archive = root / 'out' / filename
                self.assertEqual(hashlib.sha256(archive.read_bytes()).hexdigest(), download['sha256'])
                self.assertEqual(hashlib.sha256(files['layers.json']).hexdigest(), download['layersSha256'])
                with zipfile.ZipFile(archive) as package:
                    self.assertEqual(files['layers.json'], package.read('linux-v2/layers.json'))
                    self.assertEqual(5, len(package.namelist()))


if __name__ == '__main__':
    unittest.main(verbosity=2)
