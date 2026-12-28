"""Run with Python -B. Set SUGAR_TEST_GRADLE and JAVA_HOME for the offline CLI check."""
import contextlib
import io
import json
import os
from pathlib import Path
import tempfile
import unittest


ASSETS = Path(__file__).resolve().parents[1] / 'app/src/main/assets'


class GradleRunnerTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.enterContext(contextlib.chdir(temp.name))
        self.root = Path.cwd() / 'sample app'
        self.root.mkdir()
        (self.root / 'settings.gradle').write_text("rootProject.name = 'sample'\ninclude ':app'\n")
        (self.root / 'app').mkdir()
        (self.root / 'app/build.gradle').write_text("plugins { id 'java' }\n")
        self.kit = Path.cwd() / 'kit'
        (self.kit / 'sdk').mkdir(parents=True)
        (self.kit / 'usr/bin').mkdir(parents=True)
        (self.kit / 'usr/bin/aapt2').touch()
        self.java = self.kit / 'jdk'
        (self.java / 'bin').mkdir(parents=True)
        (self.java / 'bin' / ('java.exe' if os.name == 'nt' else 'java')).touch()
        self.cli = self.kit / 'gradle/lib/gradle-gradle-cli-main-9.8.2.jar'
        self.cli.parent.mkdir(parents=True)
        self.cli.touch()
        self.ns = {'__name__': 'sugar_test'}
        app = (ASSETS / 'sugar_app.py').read_text(encoding='utf-8')
        runner = (ASSETS / 'sugar_gradle.py').read_text(encoding='utf-8')
        exec(app.replace('def build():', runner + '\n\ndef build():'), self.ns)
        self.ns.update(KIT=self.kit, kit_ready=lambda: True,
                       android_env=lambda: dict(JAVA_HOME=str(self.java), PATH=str(self.java / 'bin'),
                                                LANG='C.UTF-8', FAKE_HOST_TOKEN='not inherited'))

    def test_paths_and_tasks(self):
        for folder in ('..', '../sample app', self.root, 'sample app/../sample app'):
            with self.assertRaisesRegex(SystemExit, 'gradle_path'):
                self.ns['gradle_project'](folder, 'tasks')
        for task in ('clean', 'assembleRelease', ':x::test', '-I:test', '--online', 'tasks --scan',
                     'test\n', ':app:assembleDebug;id', 'app/child:test', ':..:test'):
            with self.assertRaisesRegex(SystemExit, 'gradle_task'):
                self.ns['gradle_project'](self.root.name, task)
        for task in ('tasks', 'test', 'assembleDebug', 'app:test', ':feature:app-1:assembleDebug'):
            self.assertTrue(self.ns['_SG_TASK'].fullmatch(task))
        with self.assertRaisesRegex(SystemExit, 'gradle_task'):
            self.ns['gradle_project'](self.root.name, 'tasks', '--online')

    def test_links_and_cache_configuration(self):
        path = self.root / '.gradle/sugardot-v2/gradle/init.gradle'
        path.parent.mkdir(parents=True)
        path.touch()
        with self.assertRaisesRegex(SystemExit, 'gradle_home'):
            self.ns['gradle_project'](self.root.name, 'tasks')
        if os.name == 'posix':
            Path('redirect').symlink_to(self.root, target_is_directory=True)
            with self.assertRaisesRegex(SystemExit, 'gradle_symlink'):
                self.ns['gradle_project']('redirect', 'tasks')

    def test_wrapper_and_sdk_are_never_rewritten(self):
        wrapper = self.root / 'gradle/wrapper/gradle-wrapper.properties'
        wrapper.parent.mkdir(parents=True)
        for version in ('8.12', '9.8.2-rc-1', '9.8.2'):
            source = 'distributionUrl=https\\://services.gradle.org/distributions/gradle-' + version + '-all.zip\n'
            wrapper.write_text(source)
            if version != '9.8.2':
                with self.assertRaisesRegex(SystemExit, 'gradle_wrapper_mismatch'):
                    self.ns['gradle_project'](self.root.name, 'tasks')
            else:
                self.assertEqual(self.ns['_sg_project'](self.root.name, 'tasks'), self.root)
            self.assertEqual(wrapper.read_text(), source)
        local = self.root / 'local.properties'
        local.write_text('sdk.dir=/desktop/SDK\n')
        with self.assertRaisesRegex(SystemExit, 'gradle_sdk_mismatch'):
            self.ns['gradle_project'](self.root.name, 'tasks')
        self.assertEqual(local.read_text(), 'sdk.dir=/desktop/SDK\n')

    def test_command_and_cache(self):
        for online in (False, True):
            args, env = self.ns['_sg_command'](self.root, ':app:test', online)
            self.assertEqual('--offline' in args, not online)
            self.assertEqual(args[-1], ':app:test')
            self.assertNotIn('FAKE_HOST_TOKEN', env)
            self.assertNotIn('GRADLE_OPTS', env)
            self.assertIn('-Dorg.gradle.native=false', env['JAVA_TOOL_OPTIONS'])
            self.assertIn('-Pandroid.aapt2FromMavenOverride=' + str(self.kit / 'usr/bin/aapt2'), args)
            for key in ('HOME', 'GRADLE_USER_HOME', 'TMPDIR', 'ANDROID_USER_HOME'):
                self.assertTrue(Path(env[key]).is_relative_to(self.root))

    def test_prepare_trust_only_for_online_v2(self):
        calls = []
        self.ns.update(V2=self.kit, _sg_java_trust=lambda kit, env: calls.append(kit))
        self.ns['_sg_command'](self.root, 'test', False)
        self.assertEqual(calls, [])
        self.ns['_sg_command'](self.root, 'test', True)
        self.assertEqual(calls, [self.kit])

    def test_trust_rejects_missing_jdk_link(self):
        with self.assertRaisesRegex(SystemExit, 'gradle_trust_store'):
            self.ns['_sg_java_trust'](self.kit, self.ns['android_env']())
        self.assertFalse((self.kit / 'etc').exists())

    def test_existing_apk_not_reported(self):
        apk = self.root / 'app/build/outputs/apk/debug/old.apk'
        apk.parent.mkdir(parents=True)
        apk.write_bytes(b'old')
        before = self.ns['_sg_outputs'](self.root, ':app:assembleDebug')
        self.assertIn(apk, before)
        self.assertEqual(before, self.ns['_sg_outputs'](self.root, ':app:assembleDebug'))
        apk.write_bytes(b'changed')
        self.assertNotEqual(before, self.ns['_sg_outputs'](self.root, ':app:assembleDebug'))
        self.assertFalse(self.ns['_sg_outputs'](self.root, 'tasks'))

    @unittest.skipUnless(os.getenv('SUGAR_TEST_GRADLE'), 'set SUGAR_TEST_GRADLE to a local Gradle 9.8.2 distribution')
    def test_real_gradle_offline(self):
        self.java = Path(os.environ['JAVA_HOME'])
        dist = Path(os.environ['SUGAR_TEST_GRADLE'])
        kit = self.kit

        class LocalKit:
            def __truediv__(self, name):
                return dist if name == 'gradle' else kit / name

        self.ns['KIT'] = LocalKit()
        (self.root / 'gradlew').write_text('exit 1\n')
        with (self.root / 'app/build.gradle').open('a') as script:
            script.write('''
assert gradle.startParameter.offline
assert gradle.startParameter.maxWorkerCount == 1
assert System.getProperty('org.gradle.native') == 'false'
assert file(System.getProperty('user.home')).canonicalFile == rootProject.file('.gradle/sugardot-v2').canonicalFile
assert gradle.gradleUserHomeDir.canonicalFile == rootProject.file('.gradle/sugardot-v2/gradle').canonicalFile
''')
        source = self.root / 'app/src/main/java/Hello.java'
        source.parent.mkdir(parents=True)
        source.write_text('public class Hello {}\n')
        capture = io.StringIO()
        with contextlib.redirect_stdout(capture):
            try:
                self.ns['gradle_project'](self.root.name, ':app:test')
            except SystemExit:
                self.fail(capture.getvalue())
        result = json.loads(capture.getvalue())
        self.assertTrue(result['ok'] and result['offline'])
        self.assertTrue((self.root / 'app/build/classes/java/main/Hello.class').is_file())
        self.assertFalse(result['artifacts'])


if __name__ == '__main__':
    unittest.main()
