import hashlib
import importlib.util
import json
from pathlib import Path
import stat
import tempfile
import unittest
import zipfile

spec = importlib.util.spec_from_file_location("engine_update", Path(__file__).with_name("make-engine-update.py"))
module = importlib.util.module_from_spec(spec)
spec.loader.exec_module(module)


class EngineUpdatePublisherTest(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory(prefix="sugardot-engine-test-")
        self.addCleanup(self.temp.cleanup)
        self.folder = Path(self.temp.name)
        self.version = "0.2.2-rc.5-android-arm64-0123456789"
        self.entries = {module.ENTRY: "export default 1", module.PRELOAD: "'use strict'", "engine-version.txt": self.version}
        (self.folder / "engine-version.txt").write_text(self.version)
        self.record = {
            "applicationId": module.PACKAGE, "buildType": "release", "versionCode": 118, "abi": module.ARM64,
            "engineRuntime": module.ENGINE_RUNTIME,
            "source": {"dirty": False}, "engineSha256": "B" * 64,
        }

    def bundle(self, entries=None):
        with zipfile.ZipFile(self.folder / "engine.zip", "w") as archive:
            for name, data in (self.entries if entries is None else entries).items():
                archive.writestr(name, data)

    def test_payload_names_the_exact_apk_and_engine(self):
        self.bundle()
        payload, name = module.make_payload(self.record, self.folder, 8, {"zh": "修复通信"})
        self.assertEqual("SugarDot-Agent-8-arm64-v8a.zip", name)
        self.assertEqual(f"https://github.com/yan450863-ui/SugarDot/releases/download/agent-engine-8/{name}", payload["url"])
        self.assertEqual(2, payload["format"])
        self.assertEqual(118, payload["hostVersionCode"])
        self.assertEqual(module.PACKAGE, payload["packageName"])
        self.assertEqual(module.ARM64, payload["abi"])
        self.assertEqual("b" * 64, payload["baseEngineSha256"])
        self.assertEqual("android-node24-v1", payload["runtime"])
        data = (self.folder / "engine.zip").read_bytes()
        self.assertEqual(len(data), payload["size"])
        self.assertEqual(hashlib.sha256(data).hexdigest(), payload["sha256"])
        self.assertRegex(payload["version"], r"^0\.2\.2-rc\.5-android-arm64-[0-9a-f]{10}$")
        self.assertEqual("修复通信", json.loads(json.dumps(payload, ensure_ascii=False))["notes"]["zh"])

    def test_rejects_dirty_debug_and_non_arm64_hosts(self):
        self.bundle()
        for change in ({"source": {"dirty": True}}, {"buildType": "debug"}, {"abi": "x86_64"}):
            with self.subTest(change=change), self.assertRaises(ValueError):
                module.make_payload({**self.record, **change}, self.folder, 1, {})

    def test_requires_android_node_runtime_and_valid_host_identity(self):
        self.bundle()
        for change in (
            {"engineRuntime": "linux-node24-v1"},
            {"engineRuntime": None},
            {"applicationId": "other.package"},
            {"versionCode": 0},
            {"versionCode": True},
            {"versionCode": 2**63},
            {"engineSha256": "short"},
            {"source": {}},
        ):
            with self.subTest(change=change), self.assertRaises(ValueError):
                module.make_payload({**self.record, **change}, self.folder, 1, {})
        for revision in (0, -1, True, 1.5, 2**63):
            with self.subTest(revision=revision), self.assertRaises(ValueError):
                module.make_payload(self.record, self.folder, revision, {})
        missing_runtime = dict(self.record)
        missing_runtime.pop("engineRuntime")
        with self.assertRaises(ValueError):
            module.make_payload(missing_runtime, self.folder, 1, {})

    def test_rejects_repackaging_the_builtin_engine_as_an_update(self):
        self.bundle()
        sha = hashlib.sha256((self.folder / "engine.zip").read_bytes()).hexdigest()
        with self.assertRaises(ValueError):
            module.make_payload({**self.record, "engineSha256": sha.upper()}, self.folder, 9, {})

    def test_rejects_linux_history_and_wrong_or_malformed_engine_architecture(self):
        for version in (
            "0.2.2-rc.5-linux-arm64-0123456789",
            "0.2.2-rc.5-android-x64-0123456789",
            "0.2.2-rc.5-android-x86_64-0123456789",
            "0.2.2-rc.5-android-arm64-012345678",
            "0.2.2-rc.5-android-arm64-012345678G",
            "0.2.1-rc.5-android-arm64-0123456789",
        ):
            with self.subTest(version=version):
                (self.folder / "engine-version.txt").write_text(version)
                self.bundle({**self.entries, "engine-version.txt": version})
                with self.assertRaises(ValueError):
                    module.make_payload(self.record, self.folder, 1, {})

    def test_both_launch_scripts_must_be_nonempty_regular_files(self):
        for path in (module.ENTRY, module.PRELOAD):
            remaining = {name: data for name, data in self.entries.items() if name != path}
            link = zipfile.ZipInfo(path)
            link.create_system = 3
            link.external_attr = (stat.S_IFLNK | 0o777) << 16
            for kind, replacement in (('missing', {}), ('empty', {path: b''}),
                                      ('directory', {path + '/': b''}), ('symlink', {link: 'other.js'})):
                self.bundle({**remaining, **replacement})
                with self.subTest(path=path, kind=kind), self.assertRaisesRegex(ValueError, path):
                    module.make_payload(self.record, self.folder, 1, {})

    def test_rejects_ambiguous_paths_and_linux_addons_even_with_android_version(self):
        for path in ("../escape", "./.installed", "./engine-version.txt", "a//b", "/root", "C:\\bad",
                     "node_modules/@deepseek-ai/node-addon-system-linux-arm64/bin/glibc/system.node",
                     "lib/libvips.so.8.1", "lib/libnode.so"):
            self.bundle({**self.entries, path: "no"})
            with self.subTest(path=path), self.assertRaises(ValueError):
                module.make_payload(self.record, self.folder, 1, {})

    def test_rejects_wrong_engine_version(self):
        for version in ({}, {"engine-version.txt": "wrong"}):
            self.bundle({module.ENTRY: "no", module.PRELOAD: "no", **version})
            with self.assertRaisesRegex(ValueError, "version"):
                module.make_payload(self.record, self.folder, 1, {})


if __name__ == "__main__":
    unittest.main()
