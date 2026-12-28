"""Build a pinned local ARM64 programming extension from verified offline inputs."""
import argparse
import hashlib
import json
from pathlib import Path
import zipfile


V1 = 'edab22e385fa86b999f84c5e2b87770576ca52538ec6b99ebd8ad701cee89ce9'
PLATFORM = 'd9eb9da824d9e247a352f570f01e1169e725b2954bca9e283a71786c59b59f9a'
TOOLS = {
    'aapt2': '7512ff7e381bea6fd310b6f6e347422c8fda21e07c6e3f0162742e95eb9d7f98',
    'aidl': '8c97356b8bba8f7aad44cfd408e3ee24c66a1258244b5d08af1c9249f50dd659',
    'zipalign': 'e8856fb24b10095eb6e940c577ce96d89ddbfc45aa0f7eeaef1597ef68f11a12',
    'split-select': 'fb7f0c3c87dbd4243d7e1277ba64ded2399389244058b6a4c969cc615360766c',
}
# Debian trixie ARM64. AGP checks for the build-tools dexdump binary before compiling Java.
DEXDUMP_PACKAGES = {
    'dexdump': '900dec4e9be84dbe0b4a79cc33ecd5fcb150abd4728213345da093db418f6b7e',
    'android-libart': '1bec73ce9e89e2919d88a24bc0c0299e196773d8bd3fa1a193f30ed95dc4c915',
    'android-libnativebridge': '7c5b07d4414c13a944748d0e797bfe155f7fff2852a7f98a6d67a90e207d7d7f',
    'android-libnativeloader': '4fa10437feed00b146453269dc71748f632269ff91fa57029315c494c335059c',
    'libatomic1': '7ccff90234484bf21ae5ecb79d25b6a84b2f4038f65dd139085b2e3a937cd8dc',
    'libtinyxml2-11': '596a10c41466c126c61ecfeed5d31f515066abccf5b2a2a6587e85473540eca9',
}


def digest(file):
    with file.open('rb') as stream:
        return hashlib.file_digest(stream, 'sha256').hexdigest()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    for name in ('v1', 'platform', 'gradle', 'sdk', 'output'):
        parser.add_argument('--' + name, type=Path, required=True)
    args = parser.parse_args()
    if digest(args.v1) != V1 or digest(args.platform / 'android-36/android.jar') != PLATFORM:
        raise ValueError('Incorrect Java kit or platform')
    lock = json.loads((args.platform / 'platform-lock.json').read_text('utf-8-sig'))
    contents = {}
    for name, expected in lock['files'].items():
        if not name.startswith('android-36/') or '..' in name.split('/') or digest(args.platform / name) != expected:
            raise ValueError('Invalid platform input ' + name)
        contents['sdk/platforms/' + name] = args.platform / name
    for name, expected in TOOLS.items():
        p = args.platform / 'linux-arm64' / name
        if digest(p) != expected:
            raise ValueError('Incorrect ARM64 binary ' + name)
        contents['sdk/build-tools/36.0.0/' + name] = p
    for name, expected in DEXDUMP_PACKAGES.items():
        deb = args.platform / 'linux-arm64/dexdump-deps' / (name + '.deb')
        if digest(deb) != expected:
            raise ValueError('Incorrect ARM64 package ' + name)
        contents[deb.name] = deb
    for name in ('source.properties', 'core-lambda-stubs.jar', 'NOTICE.txt'):
        contents['sdk/build-tools/36.0.0/' + name] = args.sdk / 'build-tools/36.0.0' / name
    # The D8 from the Java-only kit predates Kotlin 2.4 metadata.
    dex = args.sdk / 'build-tools/37.0.0/lib/d8.jar'
    if digest(dex) != 'a26ee56252adcff6752c379ae255a0ad538ebec60189e078ec6855487107637d':
        raise ValueError('Wrong SDK 37 D8')
    contents['d8.jar'] = dex
    contents['notices/build-tools-37-NOTICE.txt'] = args.sdk / 'build-tools/37.0.0/NOTICE.txt'
    contents['notices/android-sdk-license.txt'] = args.platform / 'android-sdk-license.txt'
    for name in ('lib/gradle-launcher-9.8.2.jar', 'lib/kotlin-compiler-embeddable-2.4.10.jar', 'lib/kotlin-stdlib-2.4.10.jar'):
        if not (args.gradle / name).is_file():
            raise ValueError('Wrong Gradle distribution')
    for name in ('LICENSE', 'NOTICE', 'README', 'bin/gradle'):
        contents['gradle/' + name] = args.gradle / name
    for file in (args.gradle / 'lib').rglob('*'):
        if file.is_file():
            contents['gradle/' + file.relative_to(args.gradle).as_posix()] = file
    inventory = {}
    with zipfile.ZipFile(args.v1) as base, zipfile.ZipFile(args.output, 'x') as out:
        def add(name, content):
            info = zipfile.ZipInfo(name, (2026, 1, 1, 0, 0, 0))
            info.create_system = 3
            info.external_attr = 0o100644 << 16
            inventory[name] = hashlib.sha256(content).hexdigest()
            out.writestr(info, content, compress_type=zipfile.ZIP_STORED if name.endswith(('.jar', '.deb')) else zipfile.ZIP_DEFLATED)
        for name in sorted(base.namelist()):
            if name not in ('android.jar', 'd8.jar'):
                add(name, base.read(name))
        for name, file in sorted(contents.items()):
            add(name, file.read_bytes())
    report = dict(sha256=digest(args.output), size=args.output.stat().st_size, entries=inventory)
    args.output.with_suffix('.json').write_text(json.dumps(report, indent=2), 'utf-8')
    print(report['size'], report['sha256'], len(inventory))


if __name__ == '__main__':
    main()
