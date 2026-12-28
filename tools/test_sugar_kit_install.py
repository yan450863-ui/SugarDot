"""Small offline fixtures only. No access to an installed kit, network or real keys."""
import importlib.util
import io
import os
from pathlib import Path
import stat
import tarfile
import tempfile
import unittest
from unittest.mock import patch
import zipfile


SCRIPT = Path(__file__).resolve().parents[1] / 'app/src/main/assets/sugar_kit_install.py'
spec = importlib.util.spec_from_file_location('kit_install', SCRIPT)
kit = importlib.util.module_from_spec(spec)
spec.loader.exec_module(kit)


def deb(path, files, links=None):
    buf = io.BytesIO()
    with tarfile.open(fileobj=buf, mode='w:xz', preset=0) as tar:
        for name in files:
            item = tarfile.TarInfo('./' + name)
            item.size = 1
            item.mode = 0o755
            tar.addfile(item, io.BytesIO(b'x'))
        for name, target in (links or {}).items():
            item = tarfile.TarInfo('./' + name)
            item.type = tarfile.SYMTYPE
            item.linkname = target
            tar.addfile(item)
    with path.open('wb') as ar:
        ar.write(b'!<arch>\n')
        for name, data in [('debian-binary', b'2.0\n'), ('control.tar.xz', b'ignored'),
                           ('data.tar.xz', buf.getvalue())]:
            ar.write(f'{name:<16}{0:<12}{0:<6}{0:<6}{100644:<8}{len(data):<10}\x60\n'.encode())
            ar.write(data)
            if len(data) % 2:
                ar.write(b'\n')


class KitInstallTest(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name).resolve()
        self.src = self.root / 'sources'
        self.src.mkdir()
        self.stage = self.root / '.sugar-android-2.pending'
        pending = patch.object(kit, 'PENDING', self.stage)
        pending.start()
        self.addCleanup(pending.stop)

    def placeholders(self):
        for name in kit.INPUTS:
            (self.src / name).write_bytes(b'x')

    def test_platform_and_destination_guards(self):
        self.assertEqual((24, 32), (len(kit.DEBS), len(set(kit.INPUTS))))
        with patch.object(kit.sys, 'platform', 'win32'):
            with self.assertRaisesRegex(ValueError, 'ARM64'):
                kit.main([str(self.src), str(self.stage)])
        with patch.object(kit.sys, 'platform', 'linux'), patch.object(kit.os, 'uname', create=True) as uname:
            uname.return_value.machine = 'x86_64'
            with self.assertRaisesRegex(ValueError, 'ARM64'):
                kit.main([str(self.src), str(self.stage)])
        with self.assertRaisesRegex(ValueError, 'staging'):
            kit.assemble(self.src, self.root / 'sugar-android-2')
        self.placeholders()
        self.stage.mkdir()
        sentinel = self.stage / 'keep'
        sentinel.write_bytes(b'unchanged')
        with self.assertRaises(FileExistsError):
            kit.assemble(self.src, self.stage)
        self.assertEqual(sentinel.read_bytes(), b'unchanged')

    def test_missing_empty_and_bad_archive_leave_no_pending(self):
        self.placeholders()
        missing = self.src / 'dexdump.deb'
        missing.rename(self.src / 'other.deb')
        with self.assertRaises(FileNotFoundError):
            kit.assemble(self.src, self.stage)
        missing.touch()
        with self.assertRaisesRegex(ValueError, 'dexdump'):
            kit.assemble(self.src, self.stage)
        missing.write_bytes(b'x')
        with self.assertRaises(zipfile.BadZipFile):
            kit.assemble(self.src, self.stage)
        self.assertFalse(self.stage.exists())
        self.assertTrue((self.src / 'other.deb').exists())

    def test_exact_archive_paths_and_required_files(self):
        name = 'build-tools_r36_linux.zip'
        path = self.src / name
        with zipfile.ZipFile(path, 'w') as z:
            z.writestr('android-36/lib/apksigner.jar', b'wrong prefix')
        with self.assertRaisesRegex(ValueError, 'missing entry'):
            kit.extract_zip(path, self.stage)
        with zipfile.ZipFile(self.src / kit.GRADLE, 'w') as z:
            for n in kit.GRADLE_REQUIRED:
                z.writestr(kit.GRADLE_ROOT + n, b'x')
        with self.assertRaisesRegex(ValueError, 'incomplete Gradle'):
            kit.extract_zip(self.src / kit.GRADLE, self.stage)
        self.assertFalse(self.stage.exists())

    def test_wrong_tool_architecture_and_non_file_source(self):
        self.placeholders()
        tool = self.src / 'aapt2'
        tool.write_bytes(bytes.fromhex('7f454c460201') + bytes(12) + bytes.fromhex('3e00'))
        with self.assertRaisesRegex(ValueError, 'ARM64 tool'):
            kit.prepare_sdk(self.stage, self.src, {})
        tool.unlink()
        tool.mkdir()
        with self.assertRaisesRegex(ValueError, 'invalid file'):
            kit.assemble(self.src, self.stage)
        self.assertFalse(self.stage.exists())

    def test_unsafe_zip_paths_and_links(self):
        path = self.src / kit.GRADLE
        for bad in ('../outside', '/absolute', 'a//b', 'a/./b', 'a/../b', r'a\b', 'C:/outside'):
            with self.subTest(path=bad), self.assertRaisesRegex(ValueError, 'unsafe'):
                with zipfile.ZipFile(path, 'w') as z:
                    # Windows normalizes backslashes while writing ZIP names.
                    z.writestr(kit.GRADLE_ROOT + 'lib/' + bad.replace(chr(92), '@'), b'x')
                if chr(92) in bad:
                    path.write_bytes(path.read_bytes().replace(b'a@b', b'a' + bytes([92]) + b'b'))
                kit.extract_zip(path, self.stage)
        with zipfile.ZipFile(path, 'w') as z:
            link = zipfile.ZipInfo(kit.GRADLE_ROOT + 'lib/link')
            link.external_attr = (stat.S_IFLNK | 0o777) << 16
            z.writestr(link, b'/outside')
        with self.assertRaisesRegex(ValueError, 'unsupported ZIP'):
            kit.extract_zip(path, self.stage)
        self.assertFalse(self.stage.exists())

    def test_debian_link_rewrite_and_rejection(self):
        path = self.src / 'aapt.deb'
        java = kit.JDK + '/lib/security/cacerts'
        deb(path, ['usr/bin/file'], {java: '/etc/ssl/certs/java/cacerts', 'usr/bin/tool': '../lib/tool'})
        links = {}
        kit.unpack_deb(path, self.stage, links)
        self.assertEqual(links, {java: 'etc/ssl/certs/java/cacerts', 'usr/bin/tool': 'usr/lib/tool'})
        self.assertFalse((self.stage / java).is_symlink())
        for target in ('/tmp/elsewhere', '../../../outside', '/etc/../../outside'):
            with self.assertRaises(ValueError):
                kit.link_target('usr/bin/tool', target)
        deb(path, ['usr/../../escape'])
        with self.assertRaises(ValueError):
            kit.unpack_deb(path, self.stage, {})
        self.assertFalse((self.root / 'escape').exists())

    def test_staged_layout_only(self):
        for archive, mapping in kit.SDK.items():
            with zipfile.ZipFile(self.src / archive, 'w') as z:
                for name in mapping:
                    z.writestr(name, name.encode())
                z.writestr('android-16/aapt2', b'wrong architecture')
                z.writestr('android-36/skins/NOTICE.txt', b'unused')
        with zipfile.ZipFile(self.src / kit.GRADLE, 'w') as z:
            for n in kit.GRADLE_REQUIRED:
                z.writestr(kit.GRADLE_ROOT + n, b'x')
            for i in range(706):
                z.writestr(kit.GRADLE_ROOT + f'lib/plugins/{i}.jar', b'x')
            z.writestr(kit.GRADLE_ROOT + 'bin/gradle.bat', b'unused')
        elf = b'\x7fELF\x02\x01' + bytes(12) + b'\xb7\x00'
        for tool in kit.TOOLS:
            (self.src / tool).write_bytes(elf)
        files = ['usr/bin/7z', 'usr/bin/aapt', 'usr/bin/dexdump']
        files += [kit.JDK + '/' + n for n in ('bin/java', 'bin/javac', 'bin/keytool', 'lib/modules',
                                              'lib/server/libjvm.so', 'conf/security/java.security')]
        for i, name in enumerate(kit.DEBS):
            deb(self.src / name, files if not i else ['usr/share/doc/' + name + '/copyright'])
        with patch.dict(os.environ, {'SUGAR_ANDROID_KIT': '1'}):
            kit.assemble(self.src, self.stage)
            self.assertEqual(os.environ['SUGAR_ANDROID_KIT'], '1')
        for name, expected in [('d8.jar', b'android-37.0/lib/d8.jar'), ('apksigner.jar', b'android-16/lib/apksigner.jar')]:
            self.assertEqual((self.stage / name).read_bytes(), expected)
            self.assertEqual((self.stage / kit.BUILD / 'lib' / name).read_bytes(), expected)
        self.assertEqual((self.stage / 'android.jar').read_bytes(), b'android-36/android.jar')
        self.assertEqual((self.stage / kit.BUILD / 'dexdump').read_bytes(), b'x')
        self.assertEqual((self.stage / kit.BUILD / 'aapt2').read_bytes(), elf)
        self.assertEqual((self.stage / 'usr/bin/aapt2').read_bytes(), elf)
        self.assertTrue((self.stage / 'gradle/lib/plugins/705.jar').is_file())
        self.assertTrue((self.stage / 'notices/android-sdk-license.txt').is_file())
        self.assertTrue((self.stage / 'notices/build-tools-37-NOTICE.txt').is_file())
        for path in ('ready', '.revision', 'gradle/bin/gradle.bat', kit.PLATFORM + '/skins/NOTICE.txt'):
            self.assertFalse((self.stage / path).exists())
        self.assertFalse((self.root / 'sugar-android-2').exists())


if __name__ == '__main__':
    unittest.main()
