"""Small, explicit project operations for the authorized Linux workspace."""
import hashlib
from html.parser import HTMLParser
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
import tempfile
import xml.etree.ElementTree as ET
from urllib.parse import unquote, urlsplit
import zipfile


MANIFEST = 'sugarapp.json'
LIMIT = 16 * 1024 * 1024
HELP = ('sugarapp doctor | apk|release <id> <x.y.z> | gradle <folder> assembleDebug|tasks|test [--online] | verify <id> <file.apk> | inspect <folder> | git <folder> status|diff|log|branches|init | init <id> [blank|ledger|web|python|node|android|kotlin] [--git] | '
        'check <folder> | venv <folder> | snapshot <id> <message> | pack <id> <x.y.z>')


def require(condition, msg):
    if not condition:
        sys.exit(msg)


def report(**values):
    print(json.dumps(values, ensure_ascii=False))


V1 = Path('/opt/sugar-android-java-1')
V2 = Path('/opt/sugar-android-2')
V1_HASH = 'edab22e385fa86b999f84c5e2b87770576ca52538ec6b99ebd8ad701cee89ce9'
V2_HASH = '6882b6932ad34e311122059bd8a7c6139bc49a12ff7c5770d908e66d274814a2'
V2_SIZE = 356687500
V2_FILES = ('gradle/lib/gradle-launcher-9.8.2.jar', 'gradle/lib/gradle-gradle-cli-main-9.8.2.jar',
            'gradle/lib/kotlin-compiler-embeddable-2.4.10.jar', 'gradle/lib/kotlin-stdlib-2.4.10.jar',
            'sdk/platforms/android-36/android.jar', 'sdk/build-tools/36.0.0/aapt2',
            'sdk/build-tools/36.0.0/dexdump')


def valid_kit(root):
    if os.environ.get('SUGAR_ANDROID_KIT') == '0':
        return False
    pin = V2_HASH if root == V2 else V1_HASH
    files = ('android.jar', 'd8.jar', 'apksigner.jar') + (V2_FILES if root == V2 else ())
    marker = root / 'ready'
    try:
        return (not root.is_symlink() and marker.is_file() and not marker.is_symlink()
                and marker.stat().st_size == 64 and marker.read_bytes() == pin.encode()
                and all((root / f).is_file() and not (root / f).is_symlink() and
                        (root / f).resolve() == root / f for f in files))
    except OSError:
        return False


KIT = V2 if valid_kit(V2) else V1


def kit_ready():
    return valid_kit(KIT)


def prepare_sdk(stage):
    sdk = stage / 'sdk'
    build = sdk / 'build-tools/36.0.0'
    # Install regular files instead of links so Android can also verify the layout.
    shutil.copyfile(sdk / 'platforms/android-36/android.jar', stage / 'android.jar')
    (build / 'lib').mkdir(exist_ok=True)
    for name in ('d8.jar', 'apksigner.jar'):
        shutil.copyfile(stage / name, build / 'lib' / name)
    for name in ('aapt2', 'aidl', 'split-select', 'zipalign'):
        tool = build / name
        tool.chmod(0o755)
        target = stage / 'usr/bin' / name
        target.unlink(missing_ok=True)
        shutil.copy(tool, target)
    # AGP validates these paths even when the project only uses aapt2 and D8.
    for name in ('aapt', 'dexdump'):
        shutil.copy(stage / 'usr/bin' / name, build / name)
    (stage / 'gradle/bin/gradle').chmod(0o755)
    require(all((stage / name).is_file() for name in V2_FILES), 'Incomplete V2 toolkit')


def install_kit(source, pending=False):
    require(sys.platform == 'linux' and os.uname().machine == 'aarch64' and shutil.which('dpkg-deb'), 'Requires ARM64 Debian')
    require(source.is_file() and source.stat().st_size in (172768031, V2_SIZE), 'Invalid Android kit size')
    dest, pin = (V2, V2_HASH) if source.stat().st_size == V2_SIZE else (V1, V1_HASH)
    destination = dest.with_name('.' + dest.name + '.pending') if pending else dest
    require(not destination.exists() and not destination.is_symlink(), 'Android kit already present')
    with tempfile.TemporaryDirectory(dir=dest.parent) as tmp:
        stage = Path(tmp)
        archive = stage / 'kit.zip'
        shutil.copyfile(source, archive)
        with archive.open('rb') as stream:
            require(hashlib.file_digest(stream, 'sha256').hexdigest() == pin, 'Android kit checksum mismatch')
        with zipfile.ZipFile(archive) as z:
            for name in z.namelist():
                if dest == V2 and name.startswith(('gradle/', 'sdk/', 'notices/')):
                    require(all(p not in ('', '.', '..') for p in name.split('/')), 'Invalid SDK entry')
                    z.extract(name, stage)
                    continue
                require(Path(name).name == name and name.endswith(('.deb', '.jar')), 'Invalid kit entry')
                item = Path(z.extract(name, stage))
                if name.endswith('.deb'):
                    subprocess.run(['/usr/bin/dpkg-deb', '-x', item, stage], check=True)
                    item.unlink()
        archive.unlink()
        for link in (stage / 'usr/lib/jvm').rglob('*'):
            if link.is_symlink() and str(link.readlink()).startswith('/etc/'):
                target = stage / link.readlink().relative_to('/')
                link.unlink()
                link.symlink_to(os.path.relpath(target, link.parent))
        if dest == V2:
            prepare_sdk(stage)
        (stage / 'ready').write_text(pin)
        stage.rename(destination)
    report(androidJavaKit=2 if dest == V2 else 1, sha256=pin)


def android_template(name):
    package = 'local.sugar.app_' + name.replace('-', '_')
    return {
        'AndroidManifest.xml': f'''<manifest xmlns:android="http://schemas.android.com/apk/res/android" package="{package}">
    <application android:label="@string/app_name" android:theme="@android:style/Theme.Material.Light.NoActionBar" android:debuggable="true">
        <activity android:name=".MainActivity" android:exported="true">
            <intent-filter>
                <action android:name="android.intent.action.MAIN" />
                <category android:name="android.intent.category.LAUNCHER" />
            </intent-filter>
        </activity>
    </application>
</manifest>
''',
        'res/values/strings.xml': f'<resources><string name="app_name">{name}</string></resources>',
        'src/MainActivity.java': f'''package {package};

import android.app.Activity;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.widget.Button;

public class MainActivity extends Activity {{
    @Override public void onCreate(Bundle state) {{
        super.onCreate(state);
        SharedPreferences store = getPreferences(MODE_PRIVATE);
        Button button = new Button(this);
        button.setText("Count " + store.getInt("count", 0));
        button.setOnClickListener(v -> {{
            int count = store.getInt("count", 0) + 1;
            store.edit().putInt("count", count).apply();
            button.setText("Count " + count);
        }});
        setContentView(button);
    }}
}}
'''}


def kotlin_template(name):
    files = android_template(name)
    package = files.pop('src/MainActivity.java').split(';', 1)[0]
    files['src/MainActivity.kt'] = package + '''

import android.app.Activity
import android.os.Bundle
import android.widget.Button

class MainActivity : Activity() {
    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        val store = getPreferences(MODE_PRIVATE)
        val button = Button(this)
        var count = store.getInt("count", 0)
        button.text = "Count $count"
        button.setOnClickListener {
            count++
            store.edit().putInt("count", count).apply()
            button.text = "Count $count"
        }
        setContentView(button)
    }
}
'''
    return files


def release_manifest(raw):
    ns = 'http://schemas.android.com/apk/res/android'
    ET.register_namespace('android', ns)
    root = ET.fromstring(raw)
    apps = root.findall('application')
    require(len(apps) == 1, 'Release requires one application')
    apps[0].set('{' + ns + '}debuggable', 'false')
    require(apps[0].get('{' + ns + '}testOnly', 'false') == 'false', 'Cannot release a test-only app')
    return ET.tostring(root, encoding='utf-8')


def build_apk(folder, version, data, release=False):
    require(re.fullmatch(r'[0-9]{1,4}\.[0-9]{1,3}\.[0-9]{1,3}', version), 'Expected major.minor.patch')
    major, minor, patch = map(int, version.split('.'))
    code = major * 1000000 + minor * 1000 + patch + 1
    require(code <= 2100000000, 'Version too large')
    variant = 'release-unsigned' if release else 'debug'
    target = folder / f'{folder.name}-{version}-{variant}.apk'
    require(not target.exists(), 'Choose a new version')
    if release or any(k.startswith('src/') and k.endswith('.kt') for k in data):
        require(KIT == V2 and kit_ready(), 'android_kit_missing: 请在设置 → 增强模块 → 编程工具中安装或开启 V2。')
    require(kit_ready(), 'android_kit_missing: 请在设置 → 增强模块中安装或开启编程工具。')
    return compile_apk(folder, version, code, target, data, release)


def android_env():
    java = KIT / 'usr/lib/jvm/java-21-openjdk-arm64'
    lib = KIT / 'usr/lib'
    arch = lib / 'aarch64-linux-gnu'
    env = dict(PATH=f'{java}/bin:{KIT}/usr/bin:/usr/bin:/bin', JAVA_HOME=str(java), LANG='C.UTF-8',
               LD_LIBRARY_PATH=f'{java}/lib:{java}/lib/server:{lib}:{lib}/7zip:{arch}/android:{arch}',
               JAVA_TOOL_OPTIONS='-Xmx512m -XX:ActiveProcessorCount=3 -XX:-UsePerfData -XX:-UseContainerSupport -Djava.awt.headless=true')
    return env


def android_run(work, stage, *args):
    try:
        # These are short-lived JVMs. Avoid expensive C2 compilation, particularly under ARM translation.
        env = android_env()
        if args[0] in ('java', 'javac', 'keytool'):
            env['JAVA_TOOL_OPTIONS'] += ' -XX:TieredStopAtLevel=1'
        timeout = 420 if stage in ('dex', 'kotlin') else 120
        return subprocess.run(args, cwd=work, env=env, check=True, timeout=timeout,
                              stdout=subprocess.PIPE, text=True).stdout
    except (OSError, subprocess.SubprocessError) as error:
        sys.exit(json.dumps(dict(status='failed', stage=stage, error=type(error).__name__,
                                 exitCode=getattr(error, 'returncode', None))))


def verify_signed(work):
    text = android_run(work, 'verify', 'java', '-jar', KIT / 'apksigner.jar', 'verify',
                       '--verbose', '--print-certs', 'signed.apk')
    fingerprints = re.findall(r'(?m)^Signer #\d+ certificate SHA-256 digest: ([0-9a-fA-F]{64})$', text)
    require(fingerprints, 'No verified signing certificate')
    schemes = re.findall(r'(?m)^Verified using (v[\d.]+) scheme .*: true$', text)
    android_run(work, 'alignment', 'zipalign', '-c', '4', 'signed.apk')
    return dict(certificateSha256=[s.lower() for s in fingerprints], schemes=schemes,
                verified='signature and zip alignment only', runtimeTested=False)


def verify_apk(folder, name):
    require(re.fullmatch(r'[a-zA-Z0-9][a-zA-Z0-9._-]{0,190}\.apk', name), 'Expected an APK filename')
    source = folder / name
    require(not source.is_symlink() and source.is_file() and source.stat().st_size <= 512 * 1024 * 1024,
            'Expected regular APK up to 512 MiB')
    require(kit_ready(), 'android_kit_missing')
    with tempfile.TemporaryDirectory(dir='/tmp') as tmp:
        work = Path(tmp)
        copy = work / 'signed.apk'
        shutil.copyfile(source, copy)
        result = verify_signed(work)
        with copy.open('rb') as stream:
            report(file=str(source), sha256=hashlib.file_digest(stream, 'sha256').hexdigest(), **result)


def compile_apk(folder, version, code, target, data, release):
    sdk = KIT / 'android.jar'
    signer = ('java', '-jar', KIT / 'apksigner.jar')
    with tempfile.TemporaryDirectory(dir='/tmp') as tmp:
        work = Path(tmp)
        def run(*args):
            stage = {'aapt2': 'resources', 'javac': 'compile', 'java': 'dex',
                     'zipalign': 'align', 'keytool': 'debug-key'}[args[0]]
            android_run(work, 'sign' if args[:3] == signer else stage, *args)

        for name, raw in data.items():
            path = work / name
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_bytes(release_manifest(raw) if release and name == 'AndroidManifest.xml' else raw)
        for sub in ('generated', 'classes'):
            (work / sub).mkdir()
        run('aapt2', 'compile', '--dir', 'res', '-o', 'resources.zip')
        assets = ['-A', 'assets'] if (work / 'assets').is_dir() else []
        run('aapt2', 'link', '-I', sdk, '--manifest', 'AndroidManifest.xml', '--java', 'generated',
            '--min-sdk-version', '29', '--target-sdk-version', '36' if KIT == V2 else '34', '--version-code', str(code),
            '--version-name', version, '-o', 'base.apk', 'resources.zip', *assets)
        sources = [p for sub in ('src', 'generated') for p in (work / sub).rglob('*.java')]
        kotlin = list((work / 'src').rglob('*.kt'))
        classpath, runtime = [sdk, work / 'classes'], []
        if kotlin:
            libs = KIT / 'gradle/lib'
            runtime = [libs / 'kotlin-stdlib-2.4.10.jar']
            classpath.extend(runtime + [libs / 'annotations-24.0.1.jar'])
            # Kotlin resolves references to project Java and generated R.java, javac emits those classes next.
            android_run(work, 'kotlin', 'java', '-Xmx768m', '-cp', str(libs / '*'),
                        'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler', '-no-reflect', '-no-stdlib',
                        '-jvm-target', '1.8', '-classpath', os.pathsep.join(map(str, classpath)),
                        '-d', 'classes', *kotlin, *sources)
        if sources:
            run('javac', '-proc:none', '-encoding', 'UTF-8', '--release', '8', '-Xlint:-options',
                '-classpath', os.pathsep.join(map(str, classpath)), '-d', 'classes', *sources)
        run('java', '-cp', KIT / 'd8.jar', 'com.android.tools.r8.D8', '--lib', sdk, '--min-api', '29',
            '--release' if release else '--debug', '--output', 'dex.zip', *(work / 'classes').rglob('*.class'), *runtime)
        with zipfile.ZipFile(work / 'dex.zip') as dex, zipfile.ZipFile(work / 'base.apk', 'a') as apk:
            require('classes.dex' in dex.namelist(), 'Missing classes.dex')
            for item in dex.namelist():
                if item.endswith('.dex'):
                    apk.writestr(item, dex.read(item))
        run('zipalign', '4', 'base.apk', 'aligned.apk')
        if release:
            android_run(work, 'alignment', 'zipalign', '-c', '4', 'aligned.apk')
            raw = (work / 'aligned.apk').read_bytes()
            with target.open('xb') as output:
                output.write(raw)
            return report(file=str(target), sha256=hashlib.sha256(raw).hexdigest(), format='release-unsigned-apk',
                          version=version, versionCode=code, androidApk=True, signed=False, runtimeTested=False,
                          next='请在增强模块 → 编程工具中手动签名，然后再安装。')
        # Older installs can still hold a per-kit debug key. Never rotate it on V2 import.
        legacy = V1 / 'debug.jks' if (V1 / 'debug.jks').exists() else KIT / 'debug.jks'
        key = legacy if legacy.exists() else KIT.parent / 'sugar-android-debug.jks'
        require(not key.is_symlink(), 'Invalid debug key path')
        if not key.exists():
            run('keytool', '-genkeypair', '-keystore', 'new.jks', '-storepass', 'android', '-keypass', 'android',
                '-alias', 'androiddebugkey', '-keyalg', 'RSA', '-validity', '10000', '-dname', 'CN=Android Debug')
            with key.open('xb') as output:
                output.write((work / 'new.jks').read_bytes())
        run(*signer, 'sign', '--ks', key, '--ks-pass', 'pass:android', '--out', 'signed.apk', 'aligned.apk')
        receipt = verify_signed(work)
        raw = (work / 'signed.apk').read_bytes()
        with target.open('xb') as output:
            output.write(raw)
    report(file=str(target), sha256=hashlib.sha256(raw).hexdigest(), format='debug-apk',
           version=version, versionCode=code, androidApk=True, **receipt)


def doctor():
    commands = ('bash', 'git', 'python3', 'pip3', 'node', 'npm', 'pnpm', 'corepack', 'gcc', 'g++',
                'make', 'go', 'java', 'javac', 'gradle', 'aapt2', 'd8', 'zipalign', 'apksigner')
    tools = {name: bool(shutil.which(name)) for name in commands}
    sdk = os.environ.get('ANDROID_HOME') or os.environ.get('ANDROID_SDK_ROOT')
    platforms = bool(sdk and any(f.is_file() for f in Path(sdk).glob('platforms/*/android.jar')))
    installed = kit_ready()
    binaries = {name: KIT / 'usr/lib/jvm/java-21-openjdk-arm64/bin' / name for name in ('java', 'javac', 'keytool')}
    binaries.update({name: KIT / 'usr/bin' / name for name in ('aapt2', 'zipalign')})
    missing = [name for name, path in binaries.items() if not (path.is_file() and os.access(path, os.X_OK))]
    ready = installed and not missing
    enhanced = ready and KIT == V2
    module = dict(id='android-2' if enhanced else 'android-java-1', isolated=True,
                  status='disabled' if os.environ.get('SUGAR_ANDROID_KIT') == '0' else
                         'available' if ready else 'incomplete' if installed else 'missing',
                  missingExecutables=missing, javaRelease=8, minApi=29, targetApi=36 if enhanced else 34,
                  signing='debug-or-unsigned-release' if enhanced else 'debug-only',
                  capabilities=['java.compile', 'android.dex', 'android.package', 'android.sign.debug', 'android.verify'] if ready else [],
                  commands=['check', 'apk', 'verify'] if ready else [], gradle=enhanced, kotlin=enhanced)
    if enhanced:
        module['commands'].extend(['release', 'gradle'])
        module['capabilities'].extend(['kotlin.compile', 'gradle.build', 'android.release.unsigned'])
        module.update(gradleVersion='9.8.2', kotlinVersion='2.4.10', gradleDefault='offline')
    report(modules=[module], tools=tools, androidPlatformJar=platforms, python=sys.version.split()[0],
           templates=['web', 'node', 'python', 'blank', 'ledger', 'android', 'kotlin'],
           builtInPackage=['offline-html-zip', 'static-web-zip', 'source-zip'], androidJavaKit=ready, apkBuild='not verified',
           scope='tools reports PATH only. androidJavaKit is isolated. Presence does not prove a working build.')


def inspect(folder):
    markers = {'android': ('AndroidManifest.xml', 'app/src/main/AndroidManifest.xml'),
               'gradle': ('gradlew', 'build.gradle', 'build.gradle.kts', 'settings.gradle', 'settings.gradle.kts'),
               'node': ('package.json',), 'python': ('pyproject.toml', 'requirements.txt', 'main.py', 'setup.py'),
               'web': ('index.html',), 'go': ('go.mod',), 'rust': ('Cargo.toml',),
               'cmake': ('CMakeLists.txt',), 'flutter': ('pubspec.yaml',)}
    types = [kind for kind, files in markers.items() if any((folder / f).is_file() for f in files)]
    managers = [m for lock, m in [('pnpm-lock.yaml', 'pnpm'), ('package-lock.json', 'npm'),
                                  ('yarn.lock', 'yarn')] if (folder / lock).is_file()]
    scripts = []
    package = folder / 'package.json'
    if 'node' in types and not package.is_symlink():
        require(package.stat().st_size <= 1024 * 1024, 'package.json too large')
        meta = json.loads(package.read_text(encoding='utf-8-sig'))
        require(isinstance(meta, dict) and isinstance(meta.get('scripts', {}), dict), 'Invalid package.json')
        scripts = sorted(set(meta.get('scripts', {})) & {'start', 'dev', 'test', 'check', 'build', 'lint'})
    report(types=types, lockManagers=managers, scripts=scripts, git=(folder / '.git').exists(),
           manifest=(folder / MANIFEST).is_file(), venv=(folder / '.venv/pyvenv.cfg').is_file())


def init(folder, mode, git):
    require(mode in ('web', 'node', 'python', 'blank', 'ledger', 'android', 'kotlin'), HELP)
    require(not folder.exists(), 'Project exists. Edit existing files or choose another ID.')
    if git:
        require(shutil.which('git'), 'Git unavailable')
        require(not any((parent / '.git').exists() for parent in folder.resolve().parents), 'Already inside another repository')
    name = folder.name
    if mode == 'kotlin':
        files = kotlin_template(name)
        mode = 'android'
    elif mode == 'android':
        files = android_template(name)
    elif mode in ('blank', 'ledger'):
        files = {'index.html': LEDGER if mode == 'ledger' else '<!doctype html><html lang="zh"><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1"><title>我的应用</title><main>开始制作</main></html>'}
    elif mode == 'web':
        files = {'index.html': '<!doctype html><html lang="zh"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1"><title>我的应用</title><link rel="stylesheet" href="style.css"></head><body><main><button id="counter">点击计数 · 0</button></main><script src="app.js"></script></body></html>',
                 'style.css': 'body{margin:0;font:16px system-ui}main{display:grid;min-height:100vh;place-items:center}button{padding:1em 2em;border:none;border-radius:2em;background:#265ec1;color:white;font:inherit}',
                 'app.js': "const button = document.querySelector('#counter');\nlet count = 0;\nbutton.onclick = () => { button.textContent = '点击计数 · ' + (++count); };\n"}
    elif mode == 'python':
        files = {'main.py': 'def main():\n    print("Hello, SugarDot!")\n\n\nif __name__ == "__main__":\n    main()\n', 'requirements.txt': ''}
    else:
        files = {'package.json': json.dumps({'name': name, 'private': True, 'version': '0.1.0',
                 'scripts': {'start': 'node index.js', 'test': 'node --test'}}, indent=2),
                 'index.js': "console.log('Hello, SugarDot!');\n"}
    folder.mkdir()
    for path, text in files.items():
        (folder / path).parent.mkdir(parents=True, exist_ok=True)
        (folder / path).write_text(text.replace('__APP_ID__', name), encoding='utf8')
    kind = 'inline' if mode in ('blank', 'ledger') else mode
    (folder / MANIFEST).write_text(json.dumps({'kind': kind, 'files': list(files)}, indent=2), encoding='utf8')
    (folder / '.gitignore').write_text('node_modules/\n.venv/\n__pycache__/\n.env*\n*.zip\n*.apk\n*.pem\n*.jks\n*.p12\n*.pfx\n*.keystore\n', encoding='utf8')
    command = 'apk' if kind == 'android' else 'pack'
    (folder / 'README.md').write_text(f'# {name}\n在 {MANIFEST} 的 files 中列出要交付的文件。保留存储键，升级前备份。\n'
        f'在上级目录执行 sugarapp check {name}，检查通过后执行 sugarapp {command} {name} 1.0.0。\n', encoding='utf8')
    if git:
        git_operation(folder, 'init', quiet=True)
    report(created=name, kind=kind, files=list(files), git=git)


def read_files(folder):
    manifest = folder / MANIFEST
    require(not manifest.is_symlink(), 'Invalid manifest')
    spec = {'kind': 'inline', 'files': ['index.html']}
    if manifest.exists():
        require(manifest.is_file() and manifest.stat().st_size <= 65536, 'Invalid manifest')
        spec = json.loads(manifest.read_text(encoding='utf-8-sig'))
    require(isinstance(spec, dict), 'Invalid manifest')
    kind, paths = spec.get('kind'), spec.get('files')
    require(kind in ('inline', 'web', 'python', 'node', 'android') and isinstance(paths, list) and 0 < len(paths) <= 512, 'Invalid project kind or file count')
    data, seen, total = {}, set(), 0
    for name in paths:
        require(isinstance(name, str) and re.fullmatch(r'[\w -][\w ./+-]{0,239}', name), 'Invalid file name')
        path = folder
        for part in name.split('/'):
            require(part and not part.startswith('.') and part == part.strip(' .') and part.lower() not in ('node_modules', '__pycache__'), 'Unsafe file name: ' + name)
            path /= part
            require(not path.is_symlink(), 'Symlink excluded: ' + name)
        require(name.casefold() not in seen and not name.lower().endswith(('.zip','.jks','.keystore','.pem','.key','.p12','.pfx','.env')), 'Duplicate or private file: ' + name)
        seen.add(name.casefold())
        require(path.is_file(), 'Missing file: ' + name)
        total += path.stat().st_size
        require(total <= LIMIT, 'Project exceeds 16 MiB')
        data[name] = path.read_bytes()
    require(kind != 'inline' or list(data) == ['index.html'], 'Use web kind for multiple files')
    return kind, data


class References(HTMLParser):
    def __init__(self, data):
        super().__init__()
        self.data = data

    def handle_starttag(self, tag, attrs):
        for key, value in attrs:
            if key not in ('src', 'poster') and not (tag == 'link' and key == 'href'):
                continue
            value = (value or '').strip()
            if value.lower().startswith('data:'):
                continue
            url = urlsplit(value)
            path = unquote(url.path).removeprefix('./')
            require(not url.scheme and not url.netloc and path in self.data, 'Missing or external resource: ' + path[:160])


def check(kind, data):
    if kind == 'android':
        require('AndroidManifest.xml' in data and any(k.startswith('res/') for k in data)
                and any(k.startswith('src/') and k.endswith(('.java', '.kt')) for k in data), 'Missing manifest, resources or Java/Kotlin')
        require(all(k == 'AndroidManifest.xml' or k.startswith(('res/', 'assets/')) or
                    (k.startswith('src/') and k.endswith(('.java', '.kt'))) for k in data), 'Unsupported Android layout')
        try:
            require(ET.fromstring(data['AndroidManifest.xml']).tag == 'manifest', 'Invalid manifest')
        except ET.ParseError as error:
            sys.exit(str(error))
        return
    require({'inline': 'index.html', 'web': 'index.html', 'node': 'package.json', 'python': 'main.py'}[kind] in data, 'Missing project entry')
    if 'index.html' in data:
        require(len(data['index.html']) <= 4 * 1024 * 1024, 'Page exceeds 4 MiB')
        text = data['index.html'].decode('utf8')
        require(re.search(r'<title>[^<]+</title>', text, re.I) and '</html>' in text.lower(), 'Missing title or closing html tag')
        parser = References(data)
        parser.feed(text)
        parser.close()
    module = False
    if kind == 'node':
        meta = json.loads(data['package.json'])
        require(isinstance(meta, dict), 'Invalid package.json')
        module = meta.get('type') == 'module'
    for name, raw in data.items():
        if name.endswith('.py'):
            compile(raw, name, 'exec')
        elif name.endswith('.json'):
            json.loads(raw)
        elif name.endswith(('.js', '.mjs', '.cjs')):
            require(shutil.which('node'), 'Node.js required for syntax check')
            args = ['node', '--check']
            if name.endswith('.mjs') or (module and name.endswith('.js')):
                args.append('--input-type=module')
            result = subprocess.run(args, input=raw, timeout=20)
            require(result.returncode == 0, 'JavaScript syntax check failed: ' + name)


def git_root(folder):
    require(not {'GIT_DIR', 'GIT_WORK_TREE', 'GIT_INDEX_FILE', 'GIT_COMMON_DIR'}.intersection(os.environ), 'Use the local Git repository')
    gitdir = folder / '.git'
    require(gitdir.is_dir() and not gitdir.is_symlink(), 'No local repository here. Select the project root.')
    top = subprocess.check_output(['git', 'rev-parse', '--show-toplevel'], cwd=folder).strip()
    require(Path(os.fsdecode(top)).resolve() == folder.resolve(), 'Unexpected Git root')


def git_operation(folder, operation, quiet=False):
    if operation == 'init':
        require(not (folder / '.git').is_symlink() and not (folder / '.git').exists(), 'Repository already exists')
        require(not any((parent / '.git').exists() for parent in folder.resolve().parents), 'Already inside another repository')
        subprocess.run(['git', 'init', '-q', '--initial-branch=main'], cwd=folder, check=True)
        if not quiet:
            report(repository=str(folder), initialized=True)
        return
    git_root(folder)
    commands = {
        'status': [['status', '--short', '--branch', '--untracked-files=normal']],
        'branches': [['branch', '--list', '--no-color']],
        'log': [['log', '-12', '--oneline', '--decorate', '--no-color']],
        'diff': [['diff', '--no-ext-diff', '--no-textconv', '--stat'],
                 ['diff', '--cached', '--no-ext-diff', '--no-textconv', '--stat']],
    }
    require(operation in commands, HELP)
    for cmd in commands[operation]:
        if operation == 'diff':
            print('Staged:' if '--cached' in cmd else 'Unstaged:', flush=True)
        subprocess.run(['git', '--no-pager', '--no-optional-locks', '-c', 'core.quotePath=false', *cmd],
                       cwd=folder, check=True)


def snapshot(folder, data, message):
    require(message.strip() and len(message) <= 160, 'Provide a short snapshot message')
    git_root(folder)
    require((folder / MANIFEST).is_file(), 'A sugarapp.json manifest is required for a managed snapshot')
    paths = [MANIFEST, *data]
    for extra in ('README.md', '.gitignore'):
        if (folder / extra).is_file() and not (folder / extra).is_symlink():
            paths.append(extra)
    def git(*args):
        return subprocess.check_output(['git', '--literal-pathspecs', '-c', 'user.name=SugarDot',
            '-c', 'user.email=sugardot@localhost', '-c', 'commit.gpgsign=false', *args], cwd=folder).strip()
    require(not git('diff', '--cached', '--name-only'), 'Commit or unstage existing staged changes first')
    git('add', '--', *paths)
    if git('diff', '--cached', '--name-only'):
        git('commit', '-q', '-m', message, '--', *paths)
        report(commit=git('rev-parse', 'HEAD').decode(), scope='listed files only')
    else:
        report(changed=False)


def pack(folder, version, kind, data):
    require(re.fullmatch(r'\d{1,5}\.\d{1,5}\.\d{1,5}', version), 'Expected x.y.z')
    archive = folder / f'{folder.name}-{version}.zip'
    fmt = {'inline': 'offline-html-zip', 'web': 'static-web-zip'}.get(kind, 'source-zip')
    if fmt == 'source-zip':
        data[MANIFEST] = (folder / MANIFEST).read_bytes()
    with zipfile.ZipFile(archive, 'x', zipfile.ZIP_DEFLATED) as z:
        for name, raw in data.items():
            z.writestr(name, raw)
    with zipfile.ZipFile(archive) as z:
        require(z.namelist() == list(data) and all(z.read(k) == v for k, v in data.items()), 'Archive verification failed')
    report(file=str(archive), version=version, sha256=hashlib.sha256(archive.read_bytes()).hexdigest(),
           format=fmt, androidApk=False, files=len(data), verified='archive bytes only')


# SUGAR_GRADLE_RUNNER


def build():
    args = sys.argv[1:]
    if len(args) == 2 and args[0] in ('install-android', 'stage-android'):
        require('__file__' in globals(), '请在设置 → 增强模块中导入离线包。')
        return install_kit(Path(args[1]), pending=args[0] == 'stage-android')
    if args == ['doctor']:
        return doctor()
    require(len(args) >= 2, HELP)
    action, name, *rest = args
    folder = Path(name)
    if action == 'gradle':
        require(len(rest) == 1 or len(rest) == 2 and rest[1] == '--online', HELP)
        require(KIT == V2 and kit_ready(), 'android_kit_missing: 请在设置 → 增强模块 → 编程工具中安装或开启 V2。')
        require('gradle_project' in globals(), 'Gradle runner unavailable. Use the built-in linux_exec tool.')
        if sys.platform == 'linux' and not Path('/proc/self/fd').is_dir():
            # This CLI exits after the task. Without /proc, jspawnhelper closes every
            # possible fd through PRoot (524288 on the K70) on each Java fork.
            import resource
            soft, hard = resource.getrlimit(resource.RLIMIT_NOFILE)
            if hard == resource.RLIM_INFINITY or hard > 8192:
                resource.setrlimit(resource.RLIMIT_NOFILE, (8192 if soft == resource.RLIM_INFINITY else min(soft, 8192), 8192))
        return gradle_project(folder, rest[0], online=len(rest) == 2)
    require(re.fullmatch('[a-z][a-z0-9-]{1,39}', name) or
            (action in ('inspect', 'git') and (name == '.' or re.fullmatch(r'[\w -][\w .-]{0,127}', name))), 'Invalid project ID')
    require(not folder.is_symlink(), 'Choose a regular project directory')
    if action == 'init':
        git = rest[-1:] == ['--git']
        if git:
            rest.pop()
        require(len(rest) <= 1, HELP)
        return init(folder, rest[0] if rest else 'blank', git)
    require(folder.is_dir(), 'Missing project folder')
    if action == 'verify' and len(rest) == 1:
        return verify_apk(folder, rest[0])
    if action == 'git' and len(rest) == 1:
        return git_operation(folder, rest[0])
    if action == 'inspect' and not rest:
        return inspect(folder)
    if action == 'venv' and not rest:
        target = folder / '.venv'
        require(not target.exists() and not target.is_symlink(), 'Environment already exists')
        subprocess.run([sys.executable, '-I', '-m', 'venv', '--copies', str(target)], check=True)
        return report(environment=str(target), python=str(target / 'bin/python'))
    require((action == 'check' and not rest) or (action in ('pack', 'snapshot', 'apk', 'release') and len(rest) == 1), HELP)
    kind, data = read_files(folder)
    check(kind, data)
    if action in ('apk', 'release'):
        require(kind == 'android', 'Requires Android Java or Kotlin project')
        return build_apk(folder, rest[0], data, release=action == 'release')
    if action == 'check' and kind == 'android':
        return report(kind=kind, verified='layout and manifest XML only')
    if action == 'check':
        return report(kind=kind, files=len(data), verified='structure and standalone source syntax only')
    if action == 'snapshot':
        return snapshot(folder, data, rest[0])
    return pack(folder, rest[0], kind, data)


LEDGER='<!doctype html><html lang="zh-CN"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1"><title>青禾记账</title><style>\n*{box-sizing:border-box}body{margin:auto;max-width:540px;background:#f5f5ed;color:#163f35;font:16px system-ui;padding:22px 18px}header,section,li{display:flex;align-items:center;justify-content:space-between;gap:8px}h1{font-size:23px}h2{font-size:17px;margin-top:26px}section{background:#124e44;color:white;padding:22px;border-radius:24px;margin:12px 0 22px}strong{display:block;font-size:30px;margin:5px 0 16px;overflow-wrap:anywhere}small{opacity:.85}#pie{flex:none;width:88px;height:88px;border-radius:50%;border:8px solid #ffffff21}form{display:grid;grid-template-columns:1fr 1fr;gap:10px}input,button,select{font:inherit;padding:12px;border-radius:13px;border:1px solid #d7e1d7;background:white;min-width:0;color:inherit}button{cursor:pointer}form button{background:#d0ec80;border:none;font-weight:bold}ul{padding:0}li{background:white;padding:14px;border-radius:14px;margin-bottom:7px}li span{flex:1;overflow-wrap:anywhere}li button{border:none;padding:5px;color:#8d493a}#msg{color:#914126}#month{width:158px}</style></head><body>\n<header><h1>青禾记账</h1><input aria-label="统计月份" id="month" type="month"></header><section><div>本月结余<strong id="balance"></strong><small id="totals"></small></div><div id="pie" role="img" aria-label="浅绿代表收入，橙色代表支出"></div></section>\n<form id="entry"><select id="kind" aria-label="收支"><option value="-1">支出</option><option value="1">收入</option></select><input id="date" aria-label="日期" required type="date"><input id="amount" aria-label="金额" placeholder="金额 ¥" inputmode="decimal" required><input id="memo" placeholder="备注" maxlength="40" aria-label="备注"><button type="submit" style="grid-column:1/-1">记一笔</button></form><p role="status" id="msg"></p><h2>当月明细</h2><ul id="rows"></ul><small>账单仅保存在当前浏览器或应用的本地存储中。</small>\n<script>\nconst by=id=>document.getElementById(id),key=\'sugar.__APP_ID__.ledger.1\',today=new Date(Date.now()-new Date().getTimezoneOffset()*60000).toISOString().slice(0,10);\nby(\'month\').value=today.slice(0,7);by(\'date\').value=today;\nlet data=[],last=null;\nfunction read(){last=localStorage.getItem(key);const v=JSON.parse(last??\'[]\');if(!Array.isArray(v)||v.some(x=>!Number.isSafeInteger(x.c)||typeof x.d!==\'string\'||typeof x.m!==\'string\'))throw Error();data=v}\nfunction save(next){try{if(localStorage.getItem(key)!==last)throw Error();const raw=JSON.stringify(next);localStorage.setItem(key,raw);last=raw;data=next;by(\'msg\').textContent=\'\';return true}catch{by(\'msg\').textContent=\'未保存，请检查存储空间或刷新后重试。\';return false}}\nfunction draw(){let inc=0,out=0;const list=by(\'rows\');list.replaceChildren();for(const x of data.filter(x=>x.d.startsWith(by(\'month\').value)).sort((a,b)=>b.d.localeCompare(a.d))){if(x.c>0)inc+=x.c;else out-=x.c;const li=document.createElement(\'li\'),label=document.createElement(\'span\'),del=document.createElement(\'button\');label.textContent=x.d.slice(5)+\'  \'+x.m;del.textContent=\'删除\';del.onclick=()=>{if(confirm(\'删除这笔账单？\')&&save(data.filter(y=>y!==x)))draw()};li.append(label,(x.c>0?\'+\':\'\')+(x.c/100).toFixed(2),del);list.append(li)}if(!list.children.length)list.textContent=\'这个月还没有账单\';by(\'balance\').textContent=\'¥\'+((inc-out)/100).toFixed(2);by(\'totals\').textContent=\'收入 \'+(inc/100).toFixed(2)+\' · 支出 \'+(out/100).toFixed(2);by(\'pie\').style.background=inc+out?\'conic-gradient(#d0ec80 \'+100*inc/(inc+out)+\'%,#f5a976 0)\':\'#ffffff22\'}\nby(\'entry\').onsubmit=e=>{e.preventDefault();const a=by(\'amount\').value.trim(),d=by(\'date\').value;if(!/^\\d{1,9}(\\.\\d{1,2})?$/.test(a)||Number(a)<=0||!d){by(\'msg\').textContent=\'请填写日期和有效金额，最多两位小数。\';return}if(save([{c:Math.round(Number(a)*100)*Number(by(\'kind\').value),d,m:by(\'memo\').value},...data])){by(\'month\').value=d.slice(0,7);by(\'amount\').value=\'\';by(\'memo\').value=\'\';draw()}};\nby(\'month\').onchange=draw;try{read();draw()}catch{by(\'entry\').hidden=true;by(\'entry\').onsubmit=e=>e.preventDefault();by(\'msg\').textContent=\'无法读取账单，已暂停写入以保护原数据。\'}\n</script></body></html>'
if __name__ == '__main__':
    try:
        build()
    except (OSError, ValueError, SyntaxError, subprocess.SubprocessError, zipfile.BadZipFile) as error:
        sys.exit(str(error))
