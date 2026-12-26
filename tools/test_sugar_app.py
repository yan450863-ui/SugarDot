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
