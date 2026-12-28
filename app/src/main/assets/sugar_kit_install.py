"""Assemble verified V2 inputs in a new staging directory. Kotlin owns activation."""
import os
from pathlib import Path
import posixpath
import runpy
import shutil
import stat
import sys
import tarfile
import zipfile


PENDING = Path('/opt/.sugar-android-2.pending')
DEBS = tuple(name + '.deb' for name in (
    '7zip', 'aapt', 'android-libaapt', 'android-libandroidfw', 'android-libart',
    'android-libbacktrace', 'android-libbase', 'android-libcutils', 'android-liblog',
    'android-libnativebridge', 'android-libnativeloader', 'android-libutils',
    'android-libziparchive', 'dexdump', 'libatomic1', 'libbsd0', 'libmd0',
    'libpng16-16t64', 'libprotobuf32t64', 'libtinyxml2-11', 'libzopfli1',
    'openjdk-21-jdk-headless', 'openjdk-21-jre-headless', 'zipalign',
))
TOOLS = ('aapt2', 'aidl', 'zipalign', 'split-select')
BUILD = 'sdk/build-tools/36.0.0'
PLATFORM = 'sdk/platforms/android-36'
JDK = 'usr/lib/jvm/java-21-openjdk-arm64'
GRADLE = 'gradle-9.8.2-bin.zip'
GRADLE_ROOT = 'gradle-9.8.2/'
GRADLE_REQUIRED = (
    'LICENSE', 'NOTICE', 'README', 'bin/gradle',
    'lib/gradle-launcher-9.8.2.jar', 'lib/gradle-gradle-cli-main-9.8.2.jar',
    'lib/kotlin-compiler-embeddable-2.4.10.jar', 'lib/kotlin-stdlib-2.4.10.jar',
)
# The 14 files in the platform-36_r02 lock. No skins, templates or x86 tools.
SDK = {
    'platform-36_r02.zip': {
        'android-36/' + name: PLATFORM + '/' + name for name in (
            'android.jar', 'build.prop', 'core-for-system-modules.jar', 'data/NOTICE.txt',
            'framework.aidl', 'optional/android.car.jar', 'optional/android.test.base.jar',
            'optional/android.test.mock.jar', 'optional/android.test.runner.jar',
            'optional/optional.json', 'optional/org.apache.http.legacy.jar',
            'optional/wear-sdk.jar', 'sdk.properties', 'source.properties',
        )
    },
    'build-tools_r36_linux.zip': {
        'android-16/lib/apksigner.jar': 'apksigner.jar',
        'android-16/NOTICE.txt': BUILD + '/NOTICE.txt',
        'android-16/source.properties': BUILD + '/source.properties',
        'android-16/core-lambda-stubs.jar': BUILD + '/core-lambda-stubs.jar',
    },
    'build-tools_r37_linux.zip': {
        'android-37.0/lib/d8.jar': 'd8.jar',
        'android-37.0/NOTICE.txt': 'notices/build-tools-37-NOTICE.txt',
    },
}
INPUTS = (*DEBS, *TOOLS, *SDK, GRADLE)


def check(condition, reason):
    if not condition:
        raise ValueError(reason)


def safe_name(name):
    check(name and '\\' not in name and ':' not in name and '\0' not in name and
          all(part not in ('', '.', '..') for part in name.split('/')), 'unsafe archive path')
    return name


def regular(path):
    info = path.lstat()
    check(stat.S_ISREG(info.st_mode) and info.st_size > 0, 'invalid file: ' + path.name)


def write_file(stage, name, stream, size, executable=False):
    # All archive links are deferred until regular files have been written.
    target = stage / safe_name(name)
    target.parent.mkdir(parents=True, exist_ok=True)
    with target.open('xb') as out:
        shutil.copyfileobj(stream, out, 256 * 1024)
        check(out.tell() == size, 'truncated file: ' + name)
    target.chmod(0o755 if executable else 0o644)


def extract_zip(archive, stage):
    gradle = archive.name == GRADLE
    required = ({GRADLE_ROOT + n: 'gradle/' + n for n in GRADLE_REQUIRED}
                if gradle else SDK[archive.name].copy())
    with zipfile.ZipFile(archive) as z:
        selected = {}
        total = 0
        for item in z.infolist():
            name = safe_name(item.orig_filename.removesuffix('/'))
            kind = stat.S_IFMT(item.external_attr >> 16)
            if item.is_dir():
                check(kind in (0, stat.S_IFDIR), 'invalid ZIP directory')
                continue
            check(kind in (0, stat.S_IFREG), 'unsupported ZIP entry')
            if gradle and name.startswith(GRADLE_ROOT + 'lib/'):
                dest = 'gradle/' + name[len(GRADLE_ROOT):]
            else:
                dest = required.get(name)
            if dest is None:
                continue
            total += item.file_size
            check(name not in selected and item.file_size > 0 and total <= 256 * 1024**2,
                  'invalid ZIP contents: ' + archive.name)
            selected[name] = (item, dest)
        check(required.keys() <= selected.keys(), 'missing entry: ' + archive.name)
        # 710 files under lib/ including plugins and agents, plus the script and docs.
        if gradle:
            check(len(selected) == 714, 'incomplete Gradle distribution')
        for item, dest in selected.values():
            with z.open(item) as src:
                write_file(stage, dest, src, item.file_size, dest == 'gradle/bin/gradle')


def link_target(name, target):
    # Rewrite absolute JVM links into the staged /etc tree, including the future
    # Java trust store. Store normalized targets only, relative to the kit root.
    check(target and '\\' not in target and ':' not in target, 'invalid Debian link')
    if target.startswith('/'):
        check(name.startswith('usr/lib/jvm/') and target.startswith('/etc/'), 'external Debian link')
        return safe_name(target[1:])
    dest = safe_name(posixpath.normpath(posixpath.join(posixpath.dirname(name), target)))
    check(dest.startswith(('usr/', 'etc/')), 'external Debian link')
    return dest


def unpack_deb(package, stage, links):
    # These 24 ar archives use data.tar.xz last. Stream only that member, without
    # package scripts, system package database writes or external commands.
    with package.open('rb') as ar:
        check(ar.read(8) == b'!<arch>\n', 'invalid Debian archive')
        for expected in (b'debian-binary', b'control.tar.xz', b'data.tar.xz'):
            header = ar.read(60)
            check(len(header) == 60 and header[:16].rstrip() == expected and header[58:] == b'\x60\n',
                  'invalid Debian member')
            size = int(header[48:58])
            check(size > 0, 'invalid Debian member length')
            if expected == b'debian-binary':
                check(size == 4 and ar.read(4) == b'2.0\n', 'invalid Debian format')
            elif expected == b'control.tar.xz':
                ar.seek(size + size % 2, os.SEEK_CUR)
        check(ar.tell() + size + size % 2 == os.fstat(ar.fileno()).st_size, 'truncated Debian archive')
        count = total = 0
        with tarfile.open(fileobj=ar, mode='r|xz', bufsize=256 * 1024) as tar:
            for item in tar:
                if item.isdir() and item.name == '.':
                    continue
                name = safe_name(item.name.removeprefix('./'))
                check(name.split('/')[0] in ('usr', 'etc') and name not in links, 'invalid Debian path')
                if item.isdir():
                    (stage / name).mkdir(parents=True, exist_ok=True)
                elif item.issym():
                    links[name] = link_target(name, item.linkname)
                elif item.isfile():
                    total += item.size
                    check(0 <= item.size and total <= 384 * 1024**2, 'invalid Debian file size')
                    with tar.extractfile(item) as src:
                        write_file(stage, name, src, item.size, bool(item.mode & 0o111))
                    count += 1
                else:
                    raise ValueError('unsupported Debian entry')
        check(count, 'empty Debian archive')


def install_links(stage, links):
    # A directory cannot also be a link. Create *all* parents before the first
    # symlink, so no archive-provided link is followed while placing another.
    for name in links:
        (stage / name).parent.mkdir(parents=True, exist_ok=True)
    for name, dest in links.items():
        (stage / name).symlink_to(posixpath.relpath(dest, posixpath.dirname(name)))


def prepare_sdk(stage, sources, links):
    for tool in TOOLS:
        with (sources / tool).open('rb') as src:
            header = src.read(20)
            check(header[:6] == b'\x7fELF\x02\x01' and header[18:20] == b'\xb7\x00',
                  'expected ARM64 tool: ' + tool)
            src.seek(0)
            write_file(stage, BUILD + '/' + tool, src, os.fstat(src.fileno()).st_size, True)
    (stage / 'notices/android-sdk-license.txt').write_bytes(SDK_LICENSE.replace('\n', '\r\n').encode())
    (stage / 'usr/bin').mkdir(parents=True, exist_ok=True)
    install_links(stage, links)
    for name in ('bin/java', 'bin/javac', 'bin/keytool', 'lib/modules', 'lib/server/libjvm.so'):
        regular(stage / JDK / name)
    for name in ('usr/bin/7z', 'usr/bin/aapt', 'usr/bin/dexdump', JDK + '/conf/security/java.security'):
        check((stage / name).is_file(), 'missing runtime file: ' + name)
    # Disable the module-level live kit probe before loading the shared layout.
    old = os.environ.get('SUGAR_ANDROID_KIT')
    os.environ['SUGAR_ANDROID_KIT'] = '0'
    try:
        app = runpy.run_path(str(Path(__file__).with_name('sugar_app.py')))
    finally:
        if old is None:
            os.environ.pop('SUGAR_ANDROID_KIT', None)
        else:
            os.environ['SUGAR_ANDROID_KIT'] = old
    app['prepare_sdk'](stage)
    for name in (*app['V2_FILES'], 'android.jar', 'd8.jar', 'apksigner.jar'):
        regular(stage / name)


def assemble(sources, stage):
    check(stage == PENDING and stage.parent.resolve(strict=True) == stage.parent and
          sources != stage and stage not in sources.parents, 'invalid staging directory')
    check(sources.is_absolute() and '..' not in sources.parts and
          not any(p in (sources, *sources.parents) for p in
                  (Path('/opt/sugar-android-2'), Path('/opt/sugar-android-java-1'))) and
          sources.resolve(strict=True) == sources and sources.is_dir(), 'invalid sources directory')
    for name in INPUTS:
        regular(sources / name)
    stage.mkdir(mode=0o700)  # Exclusive creation, including dangling links.
    try:
        for name in (GRADLE, *SDK):
            extract_zip(sources / name, stage)
        links = {}
        for name in DEBS:
            unpack_deb(sources / name, stage, links)
        prepare_sdk(stage, sources, links)
    except BaseException:
        shutil.rmtree(stage, ignore_errors=True)
        raise


def main(args):
    check(len(args) == 2, 'expected sources and pending directory')
    check(sys.platform == 'linux' and os.uname().machine in ('aarch64', 'arm64'), 'requires Linux ARM64')
    assemble(Path(args[0]), Path(args[1]))


# Exact Android SDK agreement from the V2 license record. The build-tools NOTICE
# contains an older agreement. Display and acceptance belong to the Android UI.
SDK_LICENSE = """Terms and Conditions

This is the Android Software Development Kit License Agreement

1. Introduction

1.1 The Android Software Development Kit (referred to in the License Agreement as the "SDK" and specifically including the Android system files, packaged APIs, and Google APIs add-ons) is licensed to you subject to the terms of the License Agreement. The License Agreement forms a legally binding contract between you and Google in relation to your use of the SDK.

1.2 "Android" means the Android software stack for devices, as made available under the Android Open Source Project, which is located at the following URL: http://source.android.com/, as updated from time to time.

1.3 A "compatible implementation" means any Android device that (i) complies with the Android Compatibility Definition document, which can be found at the Android compatibility website (http://source.android.com/compatibility) and which may be updated from time to time; and (ii) successfully passes the Android Compatibility Test Suite (CTS).

1.4 "Google" means Google Inc., a Delaware corporation with principal place of business at 1600 Amphitheatre Parkway, Mountain View, CA 94043, United States.


2. Accepting the License Agreement

2.1 In order to use the SDK, you must first agree to the License Agreement. You may not use the SDK if you do not accept the License Agreement.

2.2 By clicking to accept, you hereby agree to the terms of the License Agreement.

2.3 You may not use the SDK and may not accept the License Agreement if you are a person barred from receiving the SDK under the laws of the United States or other countries, including the country in which you are resident or from which you use the SDK.

2.4 If you are agreeing to be bound by the License Agreement on behalf of your employer or other entity, you represent and warrant that you have full legal authority to bind your employer or such entity to the License Agreement. If you do not have the requisite authority, you may not accept the License Agreement or use the SDK on behalf of your employer or other entity.


3. SDK License from Google

3.1 Subject to the terms of the License Agreement, Google grants you a limited, worldwide, royalty-free, non-assignable, non-exclusive, and non-sublicensable license to use the SDK solely to develop applications for compatible implementations of Android.

3.2 You may not use this SDK to develop applications for other platforms (including non-compatible implementations of Android) or to develop another SDK. You are of course free to develop applications for other platforms, including non-compatible implementations of Android, provided that this SDK is not used for that purpose.

3.3 You agree that Google or third parties own all legal right, title and interest in and to the SDK, including any Intellectual Property Rights that subsist in the SDK. "Intellectual Property Rights" means any and all rights under patent law, copyright law, trade secret law, trademark law, and any and all other proprietary rights. Google reserves all rights not expressly granted to you.

3.4 You may not use the SDK for any purpose not expressly permitted by the License Agreement.  Except to the extent required by applicable third party licenses, you may not copy (except for backup purposes), modify, adapt, redistribute, decompile, reverse engineer, disassemble, or create derivative works of the SDK or any part of the SDK.

3.5 Use, reproduction and distribution of components of the SDK licensed under an open source software license are governed solely by the terms of that open source software license and not the License Agreement.

3.6 You agree that the form and nature of the SDK that Google provides may change without prior notice to you and that future versions of the SDK may be incompatible with applications developed on previous versions of the SDK. You agree that Google may stop (permanently or temporarily) providing the SDK (or any features within the SDK) to you or to users generally at Google's sole discretion, without prior notice to you.

3.7 Nothing in the License Agreement gives you a right to use any of Google's trade names, trademarks, service marks, logos, domain names, or other distinctive brand features.

3.8 You agree that you will not remove, obscure, or alter any proprietary rights notices (including copyright and trademark notices) that may be affixed to or contained within the SDK.


4. Use of the SDK by You

4.1 Google agrees that it obtains no right, title or interest from you (or your licensors) under the License Agreement in or to any software applications that you develop using the SDK, including any intellectual property rights that subsist in those applications.

4.2 You agree to use the SDK and write applications only for purposes that are permitted by (a) the License Agreement and (b) any applicable law, regulation or generally accepted practices or guidelines in the relevant jurisdictions (including any laws regarding the export of data or software to and from the United States or other relevant countries).

4.3 You agree that if you use the SDK to develop applications for general public users, you will protect the privacy and legal rights of those users. If the users provide you with user names, passwords, or other login information or personal information, you must make the users aware that the information will be available to your application, and you must provide legally adequate privacy notice and protection for those users. If your application stores personal or sensitive information provided by users, it must do so securely. If the user provides your application with Google Account information, your application may only use that information to access the user's Google Account when, and for the limited purposes for which, the user has given you permission to do so.

4.4 You agree that you will not engage in any activity with the SDK, including the development or distribution of an application, that interferes with, disrupts, damages, or accesses in an unauthorized manner the servers, networks, or other properties or services of any third party including, but not limited to, Google or any mobile communications carrier.

4.5 You agree that you are solely responsible for (and that Google has no responsibility to you or to any third party for) any data, content, or resources that you create, transmit or display through Android and/or applications for Android, and for the consequences of your actions (including any loss or damage which Google may suffer) by doing so.

4.6 You agree that you are solely responsible for (and that Google has no responsibility to you or to any third party for) any breach of your obligations under the License Agreement, any applicable third party contract or Terms of Service, or any applicable law or regulation, and for the consequences (including any loss or damage which Google or any third party may suffer) of any such breach.

5. Your Developer Credentials

5.1 You agree that you are responsible for maintaining the confidentiality of any developer credentials that may be issued to you by Google or which you may choose yourself and that you will be solely responsible for all applications that are developed under your developer credentials.

6. Privacy and Information

6.1 In order to continually innovate and improve the SDK, Google may collect certain usage statistics from the software including but not limited to a unique identifier, associated IP address, version number of the software, and information on which tools and/or services in the SDK are being used and how they are being used. Before any of this information is collected, the SDK will notify you and seek your consent. If you withhold consent, the information will not be collected.

6.2 The data collected is examined in the aggregate to improve the SDK and is maintained in accordance with Google's Privacy Policy.


7. Third Party Applications

7.1 If you use the SDK to run applications developed by a third party or that access data, content or resources provided by a third party, you agree that Google is not responsible for those applications, data, content, or resources. You understand that all data, content or resources which you may access through such third party applications are the sole responsibility of the person from which they originated and that Google is not liable for any loss or damage that you may experience as a result of the use or access of any of those third party applications, data, content, or resources.

7.2 You should be aware the data, content, and resources presented to you through such a third party application may be protected by intellectual property rights which are owned by the providers (or by other persons or companies on their behalf). You may not modify, rent, lease, loan, sell, distribute or create derivative works based on these data, content, or resources (either in whole or in part) unless you have been specifically given permission to do so by the relevant owners.

7.3 You acknowledge that your use of such third party applications, data, content, or resources may be subject to separate terms between you and the relevant third party. In that case, the License Agreement does not affect your legal relationship with these third parties.


8. Using Android APIs

8.1 Google Data APIs

8.1.1 If you use any API to retrieve data from Google, you acknowledge that the data may be protected by intellectual property rights which are owned by Google or those parties that provide the data (or by other persons or companies on their behalf). Your use of any such API may be subject to additional Terms of Service. You may not modify, rent, lease, loan, sell, distribute or create derivative works based on this data (either in whole or in part) unless allowed by the relevant Terms of Service.

8.1.2 If you use any API to retrieve a user's data from Google, you acknowledge and agree that you shall retrieve data only with the user's explicit consent and only when, and for the limited purposes for which, the user has given you permission to do so. If you use the Android Recognition Service API, documented at the following URL: https://developer.android.com/reference/android/speech/RecognitionService, as updated from time to time, you acknowledge that the use of the API is subject to the Data Processing Addendum for Products where Google is a Data Processor, which is located at the following URL: https://privacy.google.com/businesses/gdprprocessorterms/, as updated from time to time. By clicking to accept, you hereby agree to the terms of the Data Processing Addendum for Products where Google is a Data Processor.


9. Terminating the License Agreement

9.1 The License Agreement will continue to apply until terminated by either you or Google as set out below.

9.2 If you want to terminate the License Agreement, you may do so by ceasing your use of the SDK and any relevant developer credentials.

9.3 Google may at any time, terminate the License Agreement with you if:
(A) you have breached any provision of the License Agreement; or
(B) Google is required to do so by law; or
(C) the partner with whom Google offered certain parts of SDK (such as APIs) to you has terminated its relationship with Google or ceased to offer certain parts of the SDK to you; or
(D) Google decides to no longer provide the SDK or certain parts of the SDK to users in the country in which you are resident or from which you use the service, or the provision of the SDK or certain SDK services to you by Google is, in Google's sole discretion, no longer commercially viable.

9.4 When the License Agreement comes to an end, all of the legal rights, obligations and liabilities that you and Google have benefited from, been subject to (or which have accrued over time whilst the License Agreement has been in force) or which are expressed to continue indefinitely, shall be unaffected by this cessation, and the provisions of paragraph 14.7 shall continue to apply to such rights, obligations and liabilities indefinitely.


10. DISCLAIMER OF WARRANTIES

10.1 YOU EXPRESSLY UNDERSTAND AND AGREE THAT YOUR USE OF THE SDK IS AT YOUR SOLE RISK AND THAT THE SDK IS PROVIDED "AS IS" AND "AS AVAILABLE" WITHOUT WARRANTY OF ANY KIND FROM GOOGLE.

10.2 YOUR USE OF THE SDK AND ANY MATERIAL DOWNLOADED OR OTHERWISE OBTAINED THROUGH THE USE OF THE SDK IS AT YOUR OWN DISCRETION AND RISK AND YOU ARE SOLELY RESPONSIBLE FOR ANY DAMAGE TO YOUR COMPUTER SYSTEM OR OTHER DEVICE OR LOSS OF DATA THAT RESULTS FROM SUCH USE.

10.3 GOOGLE FURTHER EXPRESSLY DISCLAIMS ALL WARRANTIES AND CONDITIONS OF ANY KIND, WHETHER EXPRESS OR IMPLIED, INCLUDING, BUT NOT LIMITED TO THE IMPLIED WARRANTIES AND CONDITIONS OF MERCHANTABILITY, FITNESS FOR A PARTICULAR PURPOSE AND NON-INFRINGEMENT.


11. LIMITATION OF LIABILITY

11.1 YOU EXPRESSLY UNDERSTAND AND AGREE THAT GOOGLE, ITS SUBSIDIARIES AND AFFILIATES, AND ITS LICENSORS SHALL NOT BE LIABLE TO YOU UNDER ANY THEORY OF LIABILITY FOR ANY DIRECT, INDIRECT, INCIDENTAL, SPECIAL, CONSEQUENTIAL OR EXEMPLARY DAMAGES THAT MAY BE INCURRED BY YOU, INCLUDING ANY LOSS OF DATA, WHETHER OR NOT GOOGLE OR ITS REPRESENTATIVES HAVE BEEN ADVISED OF OR SHOULD HAVE BEEN AWARE OF THE POSSIBILITY OF ANY SUCH LOSSES ARISING.


12. Indemnification

12.1 To the maximum extent permitted by law, you agree to defend, indemnify and hold harmless Google, its affiliates and their respective directors, officers, employees and agents from and against any and all claims, actions, suits or proceedings, as well as any and all losses, liabilities, damages, costs and expenses (including reasonable attorneys fees) arising out of or accruing from (a) your use of the SDK, (b) any application you develop on the SDK that infringes any copyright, trademark, trade secret, trade dress, patent or other intellectual property right of any person or defames any person or violates their rights of publicity or privacy, and (c) any non-compliance by you with the License Agreement.


13. Changes to the License Agreement

13.1 Google may make changes to the License Agreement as it distributes new versions of the SDK. When these changes are made, Google will make a new version of the License Agreement available on the website where the SDK is made available.


14. General Legal Terms

14.1 The License Agreement constitutes the whole legal agreement between you and Google and governs your use of the SDK (excluding any services which Google may provide to you under a separate written agreement), and completely replaces any prior agreements between you and Google in relation to the SDK.

14.2 You agree that if Google does not exercise or enforce any legal right or remedy which is contained in the License Agreement (or which Google has the benefit of under any applicable law), this will not be taken to be a formal waiver of Google's rights and that those rights or remedies will still be available to Google.

14.3 If any court of law, having the jurisdiction to decide on this matter, rules that any provision of the License Agreement is invalid, then that provision will be removed from the License Agreement without affecting the rest of the License Agreement. The remaining provisions of the License Agreement will continue to be valid and enforceable.

14.4 You acknowledge and agree that each member of the group of companies of which Google is the parent shall be third party beneficiaries to the License Agreement and that such other companies shall be entitled to directly enforce, and rely upon, any provision of the License Agreement that confers a benefit on (or rights in favor of) them. Other than this, no other person or company shall be third party beneficiaries to the License Agreement.

14.5 EXPORT RESTRICTIONS. THE SDK IS SUBJECT TO UNITED STATES EXPORT LAWS AND REGULATIONS. YOU MUST COMPLY WITH ALL DOMESTIC AND INTERNATIONAL EXPORT LAWS AND REGULATIONS THAT APPLY TO THE SDK. THESE LAWS INCLUDE RESTRICTIONS ON DESTINATIONS, END USERS AND END USE.

14.6 The rights granted in the License Agreement may not be assigned or transferred by either you or Google without the prior written approval of the other party. Neither you nor Google shall be permitted to delegate their responsibilities or obligations under the License Agreement without the prior written approval of the other party.

14.7 The License Agreement, and your relationship with Google under the License Agreement, shall be governed by the laws of the State of California without regard to its conflict of laws provisions. You and Google agree to submit to the exclusive jurisdiction of the courts located within the county of Santa Clara, California to resolve any legal matter arising from the License Agreement. Notwithstanding this, you agree that Google shall still be allowed to apply for injunctive remedies (or an equivalent type of urgent legal relief) in any jurisdiction.


January 16, 2019
"""


if __name__ == '__main__':
    try:
        main(sys.argv[1:])
    except Exception as exc:
        detail = ' '.join(str(exc).split())[:160]
        sys.exit('V2: ' + (detail or type(exc).__name__))
