import hashlib
import json
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest
import zipfile

SCRIPT = Path(__file__).resolve().parents[1] / 'app/src/main/assets/sugar_app.py'


class SugarAppTest(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name)

    def call(self, *args, fail=False):
        out = subprocess.run([sys.executable, '-I', '-X', 'utf8', str(SCRIPT), *args],
                             cwd=self.root, capture_output=True, encoding='utf-8')
        if fail:
            self.assertNotEqual(out.returncode, 0)
            return out.stderr
        self.assertEqual(out.returncode, 0, out.stderr)
        return json.loads(out.stdout)

    def test_android_requires_explicit_build(self):
        self.call('init', 'demo-app', 'android')
        self.assertEqual(self.call('check', 'demo-app')['kind'], 'android')
        self.assertEqual(self.call('pack', 'demo-app', '1.0.0')['format'], 'source-zip')
        self.call('apk', 'demo-app', '9000.0.0', fail=True)
        if not self.call('doctor')['androidJavaKit']:
            self.assertIn('android_kit_missing', self.call('apk', 'demo-app', '1.0.0', fail=True))
        (self.root / 'demo-app/AndroidManifest.xml').write_text('<broken>')
        self.call('apk', 'demo-app', '1.0.0', fail=True)
        self.assertFalse(list(self.root.rglob('*.apk')))

    def test_static_package(self):
        self.call('init', 'demo', 'web')
        p = self.root / 'demo'
        (p / '.env').write_text('local')
        self.assertEqual(self.call('inspect', 'demo')['types'], ['web'])
        receipt = self.call('pack', 'demo', '1.0.0')
        self.assertEqual(receipt['format'], 'static-web-zip')
        with zipfile.ZipFile(self.root / receipt['file']) as z:
            self.assertEqual(z.namelist(), ['index.html', 'style.css', 'app.js'])
        self.call('pack', 'demo', '1.0.0', fail=True)
        (p / 'app.js').write_text('function {')
        self.assertIn('app.js', self.call('check', 'demo', fail=True))
        (p / 'app.js').unlink()
        self.assertIn('Missing file', self.call('pack', 'demo', '1.0.1', fail=True))
        self.assertFalse((p / 'demo-1.0.1.zip').exists())

    def test_python_snapshot(self):
        self.call('init', 'demo', 'python', '--git')
        p = self.root / 'demo'
        (p / 'notes.txt').write_text('unlisted')
        self.assertIn('commit', self.call('snapshot', 'demo', 'initial'))
        self.assertFalse(self.call('snapshot', 'demo', 'again')['changed'])
        for op, expected in [('status', 'notes.txt'), ('diff', 'Unstaged:'), ('log', 'initial'), ('branches', 'main')]:
            text = subprocess.check_output([sys.executable, '-I', str(SCRIPT), 'git', 'demo', op], cwd=self.root)
            self.assertIn(expected.encode(), text)
        self.assertNotIn(b'notes.txt', subprocess.check_output(['git', 'ls-files'], cwd=p))
        self.assertEqual(self.call('pack', 'demo', '0.1.0')['format'], 'source-zip')
        (p / 'main.py').write_text('if :')
        self.assertIn('main.py', self.call('check', 'demo', fail=True))
        (p / 'main.py').write_text('print(2)')
        subprocess.check_call(['git', 'add', 'notes.txt'], cwd=p)
        self.assertIn('staged', self.call('snapshot', 'demo', 'next', fail=True))

    def test_node(self):
        self.call('init', 'demo', 'node')
        (self.root / 'demo/pnpm-lock.yaml').touch()
        self.assertEqual(self.call('inspect', 'demo')['lockManagers'], ['pnpm'])
        self.assertEqual(self.call('check', 'demo')['kind'], 'node')
        self.assertEqual(self.call('pack', 'demo', '1.2.3')['format'], 'source-zip')

    def test_manifest(self):
        self.call('init', 'demo', 'web')
        p = self.root / 'demo'
        for bad in ['../outside', 'x/../file', '.env', 'key.jks', 'node_modules/lib', 'index.html']:
            (p / 'sugarapp.json').write_text(json.dumps({'kind': 'web', 'files': ['index.html', bad]}))
            self.call('pack', 'demo', '1.0.0', fail=True)
        (p / 'sugarapp.json').unlink()
        self.assertIn('Missing or external', self.call('check', 'demo', fail=True))

    def test_development_and_packaging(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            def run(*args):
                return subprocess.check_output([sys.executable, '-I', str(SCRIPT), *args],
                    env=dict(os.environ, PATH='', ANDROID_HOME=tmp), cwd=tmp, text=True)

            report = json.loads(run('doctor'))
            self.assertFalse(report['tools']['gradle'])
            self.assertFalse(report['androidPlatformJar'])
            self.assertEqual(report['apkBuild'], 'not verified')
            self.assertEqual(list(root.iterdir()), [])
            jar = root / 'platforms/android-35/android.jar'
            jar.parent.mkdir(parents=True)
            jar.touch()
            self.assertTrue(json.loads(run('doctor'))['androidPlatformJar'])
            run('init', 'demo', 'ledger')
            run('check', 'demo')
            result = json.loads(run('pack', 'demo', '1.0.0'))
            self.assertFalse(result['androidApk'])
            self.assertEqual(result['format'], 'offline-html-zip')
            archive = root / result['file']
            self.assertEqual(hashlib.sha256(archive.read_bytes()).hexdigest(), result['sha256'])
            with zipfile.ZipFile(archive) as z:
                self.assertEqual(z.read('index.html'), (root / 'demo/index.html').read_bytes())


if __name__ == '__main__':
    unittest.main()
