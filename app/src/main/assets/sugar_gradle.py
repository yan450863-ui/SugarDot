# Inserted in sugar_app.py before build(). The caller authorizes the working
# directory and running project code. Gradle build scripts are executable code.
_SG_VERSION = '9.8.2'
_SG_TASK = re.compile(r':?(?:[\w][\w.-]*:)*(?:assembleDebug|test|tasks)')


def _sg_path(root, relative):
    path = root
    for part in Path(relative).parts:
        path = path / part
        require(not path.is_symlink(), 'gradle_symlink: 请使用普通项目路径，不能经过符号链接。')
    return path


def _sg_project(folder, task):
    folder = Path(folder)
    require(not folder.is_absolute() and not folder.drive and all(
        re.fullmatch(r'[\w -][\w .-]{0,127}', part) and part == part.strip(' .')
        for part in folder.parts), 'gradle_path: 请使用当前授权目录内的项目相对路径。')
    root = _sg_path(Path.cwd(), folder)
    require(root.is_dir(), 'gradle_project_missing: 找不到项目目录。')
    module = root
    for part in ['', *task.lstrip(':').split(':')[:-1]]:
        module = _sg_path(module, part)
        for name in ('build', 'build.gradle', 'build.gradle.kts', 'gradle.properties'):
            _sg_path(module, name)
    scripts = [_sg_path(root, f'{name}.gradle{ext}') for name in ('settings', 'build') for ext in ('', '.kts')]
    require(any(p.is_file() for p in scripts), 'gradle_project_missing: 请选择含 settings.gradle 或 build.gradle 的项目根目录。')
    if not any(p.is_file() for p in scripts[:2]):
        require(not any((parent / p.name).exists() for parent in root.parents for p in scripts[:2]),
                'gradle_project_root: 请从根工程使用 :模块:任务，避免 Gradle 向上查找另一个工程。')
    for name in ('gradle.properties', 'local.properties', 'gradle/gradle-daemon-jvm.properties',
                 'gradle/wrapper/gradle-wrapper.properties'):
        p = _sg_path(root, name)
        if not p.exists():
            continue
        require(p.is_file() and p.stat().st_size <= 1024 * 1024, 'gradle_config: ' + name)
        if name.endswith('gradle-wrapper.properties'):
            urls = re.findall(r'(?m)^[ \t]*distributionUrl[ \t]*[=: \t][ \t]*(.*)$', p.read_text(encoding='latin1'))
            version = re.search(r'(?:^|/)gradle-([\w.-]+)-(?:bin|all)\.zip(?:[?#].*)?$', urls[0].strip()) if len(urls) == 1 else None
            requested = version[1] if version else '无法识别'
            require(requested == _SG_VERSION, f'gradle_wrapper_mismatch: 项目指定 {requested}，工具包提供 {_SG_VERSION}。未运行或下载 wrapper，请使用匹配的工具包。')
        if name == 'local.properties':
            for value in re.findall(r'(?m)^[ \t]*sdk\.dir[ \t]*[=: \t][ \t]*(.*)$', p.read_text(encoding='latin1')):
                require(value.strip().rstrip('/') == str(KIT / 'sdk'),
                        'gradle_sdk_mismatch: local.properties 中的 sdk.dir 与手机 SDK 不符。请在项目副本中移除此项或改为 ' + str(KIT / 'sdk'))
    return root


# Debian normally creates this store in a post-install hook. dpkg-deb -x
# only supplies the JDK symlink, whose target is relative to the kit root.
_SG_IMPORT_CA = '''
import java.nio.file.*;
import java.security.KeyStore;
import java.security.cert.*;
class SugarTrust {
    public static void main(String[] args) throws Exception {
        var store = KeyStore.getInstance("JKS");
        store.load(null, null);
        try (var in = Files.newInputStream(Path.of(args[0]))) {
            var factory = CertificateFactory.getInstance("X.509");
            for (var cert : factory.generateCertificates(in)) {
                if (((X509Certificate) cert).getBasicConstraints() >= 0)
                    store.setCertificateEntry("ca-" + store.size(), cert);
            }
        }
        if (store.size() == 0) throw new CertificateException("No root certificates");
        try (var out = Files.newOutputStream(Path.of(args[1]), StandardOpenOption.CREATE_NEW)) {
            store.store(out, "changeit".toCharArray());
        }
    }
}
'''


def _sg_java_trust(kit, env, bundle=Path('/etc/ssl/certs/ca-certificates.crt')):
    error = 'gradle_trust_store: 无法生成 Java 信任库，请检查 Linux v2 根证书、编程工具 V2 和可用空间。'
    jdk = Path(env['JAVA_HOME'])
    link = jdk / 'lib/security/cacerts'
    try:
        target = _sg_path(kit, 'etc/ssl/certs/java/cacerts')
        require(kit.resolve() == kit and link.is_symlink() and link.resolve() == target, error)
        require(bundle.is_file() and 0 < bundle.stat().st_size <= 4 * 1024 * 1024, error)
        pem = bundle.read_bytes()
        fingerprint = hashlib.sha256(pem).hexdigest()
        stamp = _sg_path(kit, 'etc/ssl/certs/java/sugardot.sha256')
        if target.is_file() and 0 < target.stat().st_size < 4194304 and stamp.is_file() and stamp.stat().st_size == 129:
            if stamp.read_bytes() == (fingerprint + ' ' + hashlib.sha256(target.read_bytes()).hexdigest()).encode():
                return
        target.parent.mkdir(parents=True, exist_ok=True)
        # Build outside the project. Publish only a complete store, even if cancelled.
        with tempfile.TemporaryDirectory(dir=target.parent) as tmp:
            folder = Path(tmp)
            source, roots, store = folder / 'SugarTrust.java', folder / 'roots.pem', folder / 'cacerts'
            source.write_text(_SG_IMPORT_CA, encoding='ascii')
            roots.write_bytes(pem)
            subprocess.run([str(jdk / 'bin/java'), str(source), str(roots), str(store)], cwd=folder,
                           env=env, check=True, timeout=180, stdin=subprocess.DEVNULL,
                           stdout=subprocess.DEVNULL, stderr=subprocess.PIPE)
            checksum = hashlib.sha256(store.read_bytes()).hexdigest()
            marker = folder / 'stamp'
            marker.write_text(fingerprint + ' ' + checksum, encoding='ascii')
            store.replace(target)
            marker.replace(stamp)
    except (OSError, RuntimeError, subprocess.SubprocessError) as exc:
        sys.exit(error + ' (' + type(exc).__name__ + ')')


def _sg_command(root, task, online):
    gradle = KIT / 'gradle'
    launcher = gradle / 'lib' / f'gradle-gradle-cli-main-{_SG_VERSION}.jar'
    sdk, aapt = KIT / 'sdk', KIT / 'usr/bin/aapt2'
    require(kit_ready() and launcher.is_file() and sdk.is_dir() and aapt.is_file(),
            'android_kit_missing: Gradle 需要完整的 SugarDot-Android-2.zip，V1 仍可用于 Java 调试。')
    android = android_env()
    env = {k: android[k] for k in ('JAVA_HOME', 'PATH', 'LANG', 'LD_LIBRARY_PATH') if k in android}
    java = Path(env['JAVA_HOME']) / 'bin' / ('java.exe' if os.name == 'nt' else 'java')
    require(java.is_file(), 'gradle_jdk_missing: 请检查编程工具 V2 的 JDK。')
    if online and KIT == V2:
        _sg_java_trust(KIT, android)
    # Never use the login home, init scripts, Maven settings or credentials.
    home = _sg_path(root, '.gradle/sugardot-v2')
    cache, tmp = home / 'gradle', home / 'tmp'
    for name in ('gradle/init.gradle', 'gradle/init.gradle.kts', 'gradle/init.d', 'gradle/gradle.properties',
                 '.m2/settings.xml', '.m2/settings-security.xml'):
        require(not _sg_path(home, name).exists(), 'gradle_home: 工具缓存目录含外部配置，请检查 ' + name)
    for name in ('gradle', 'gradle/caches', 'tmp', '.android', '.m2/repository', '.kotlin'):
        _sg_path(home, name).mkdir(parents=True, exist_ok=True)
    require(not re.search(r'''['"\r\n]''', str(home)), 'gradle_path: 请使用不含引号或换行的路径。')
    jvm = ('-XX:ActiveProcessorCount=2 -XX:-UsePerfData '
           '-Dorg.gradle.native=false -Dfile.encoding=UTF-8 -Djava.awt.headless=true')
    if sys.platform == 'linux':
        jvm += ' -XX:-UseContainerSupport -Djava.net.preferIPv4Stack=true'
    elif os.name == 'nt':  # Local CLI smoke test needs Windows' socket provider.
        env['SystemRoot'] = os.environ['SystemRoot']
    env.update(HOME=str(home), GRADLE_USER_HOME=str(cache), TMPDIR=str(tmp), GRADLE_DAEMON_BIND_ADDRESS='127.0.0.1',
               ANDROID_HOME=str(sdk), ANDROID_SDK_ROOT=str(sdk), ANDROID_USER_HOME=str(home / '.android'),
               KOTLIN_USER_HOME=str(home / '.kotlin'),
               JAVA_TOOL_OPTIONS=f'{jvm} -Xmx512m "-Duser.home={home}" "-Djava.io.tmpdir={tmp}"')
    # Invoke the distribution's CLI, never the project's gradlew or a system Gradle.
    args = [str(java), '-Xmx96m', '-jar', str(launcher), '--no-daemon', '--no-watch-fs',
            '--no-parallel', '--max-workers=1', '--no-configuration-cache', '--console=plain',
            '--gradle-user-home', str(cache), '--project-dir', str(root),
            '-Dorg.gradle.java.home=' + env['JAVA_HOME'], '-Dorg.gradle.native=false',
            '-Dorg.gradle.jvmargs=-Xmx1024m -XX:MaxMetaspaceSize=512m -XX:+UseSerialGC ' + jvm,
            '-Porg.gradle.java.installations.auto-detect=false', '-Porg.gradle.java.installations.auto-download=false',
            '-Pkotlin.compiler.execution.strategy=in-process', '-Pandroid.builder.sdkDownload=false',
            '-Pandroid.aapt2FromMavenOverride=' + str(aapt)]
    if not online:
        args.append('--offline')
    return args + [task], env


def _sg_outputs(root, task):
    if task.endswith('tasks'):
        return {}
    outputs = {}
    real_root = root.resolve()
    for base, dirs, _ in os.walk(root):
        parent = Path(base)
        dirs[:] = [d for d in dirs if not d.startswith('.') and d not in ('node_modules', 'src')
                   and not (parent / d).is_symlink()]
        if 'build' not in dirs:
            continue
        dirs.remove('build')
        build = parent / 'build'
        patterns = ('outputs/apk/**/debug/*.apk', 'outputs/aar/*-debug.aar') if task.endswith('assembleDebug') else (
            'test-results/test*/TEST-*.xml', 'reports/tests/test*/index.html')
        for pattern in patterns:
            for file in build.glob(pattern):
                if file.is_symlink() or file.resolve() != real_root / file.relative_to(root) or not file.is_file():
                    continue
                info = file.stat()
                if info.st_size:
                    outputs[file] = (info.st_size, info.st_mtime_ns, info.st_ctime_ns, info.st_ino)
    return outputs


def gradle_project(folder, task, online=False):
    require(isinstance(task, str) and len(task) <= 256 and _SG_TASK.fullmatch(task) and type(online) is bool,
            'gradle_task: 只允许 assembleDebug、test、tasks，例如 :app:assembleDebug。')
    root = _sg_project(folder, task)
    command, env = _sg_command(root, task, online)
    before = _sg_outputs(root, task)
    # Keep the process in the authorized Linux job's process group for cancellation.
    tail = b''
    with subprocess.Popen(command, cwd=root, env=env, stdin=subprocess.DEVNULL,
                          stdout=subprocess.PIPE, stderr=subprocess.STDOUT) as process:
        for chunk in iter(lambda: process.stdout.read(16384), b''):
            tail = (tail + chunk)[-8192:]
        code = process.wait()
    artifacts = []
    if code == 0:
        for file, state in sorted(_sg_outputs(root, task).items()):
            if state != before.get(file):
                artifact = dict(file=str(file.relative_to(Path.cwd())), size=state[0])
                if file.suffix in ('.apk', '.aar'):
                    with file.open('rb') as stream:
                        artifact['sha256'] = hashlib.file_digest(stream, 'sha256').hexdigest()
                artifacts.append(artifact)
    result = dict(ok=code == 0, exitCode=code, task=task, offline=not online, gradleVersion=_SG_VERSION,
                  artifacts=artifacts[:32], artifactCount=len(artifacts), output=tail.decode('utf-8', 'replace').strip())
    if code and not online and re.search(r'offline mode|not available for offline|could not resolve|no cached version', result['output'], re.I):
        result['hint'] = '当前离线运行。若缺少 Maven 插件或依赖，请确认仓库并获得联网许可后显式使用 --online。'
    if code == 0 and task.endswith('assembleDebug') and not artifacts:
        result['hint'] = '任务成功，标准输出目录没有新增或更新的调试 APK/AAR。未将旧包计入产物。'
    report(**result)
    if code:
        raise SystemExit(1)
    return result
