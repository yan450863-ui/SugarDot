import importlib.util
import json
from pathlib import Path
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
        self.version = "0.2.2-rc.5-linux-arm64-fixture"
        (self.folder / "engine-version.txt").write_text(self.version)
        self.record = {
            "applicationId": module.PACKAGE, "buildType": "release", "versionCode": 111, "abi": "arm64-v8a",
            "source": {"dirty": False}, "engineSha256": "b" * 64,
        }

    def bundle(self, entries=None):
        with zipfile.ZipFile(self.folder / "engine.zip", "w") as archive:
            for name, data in (entries or {module.ENTRY: "export default 1", "engine-version.txt": self.version}).items():
                archive.writestr(name, data)

    def test_payload_names_the_exact_apk_and_engine(self):
        self.bundle()
        payload, name = module.make_payload(self.record, self.folder, 8, {"zh": "修复通信"})
        self.assertEqual("SugarDot-Agent-8-arm64-v8a.zip", name)
        self.assertEqual(111, payload["hostVersionCode"])
        self.assertEqual("b" * 64, payload["baseEngineSha256"])
        self.assertEqual("修复通信", json.loads(json.dumps(payload, ensure_ascii=False))["notes"]["zh"])

    def test_rejects_dirty_debug_and_non_arm64_hosts(self):
        self.bundle()
        for change in ({"source": {"dirty": True}}, {"buildType": "debug"}, {"abi": "x86_64"}):
            with self.subTest(change=change), self.assertRaises(ValueError):
                module.make_payload({**self.record, **change}, self.folder, 1, {})

    def test_rejects_archive_traversal_and_missing_entry(self):
        for entries in ({"../escape": "no"}, {"other.js": "no"}):
            self.bundle(entries)
            with self.assertRaises(ValueError):
                module.make_payload(self.record, self.folder, 1, {})

    def test_rejects_wrong_engine_version(self):
        self.bundle({module.ENTRY: "no", "engine-version.txt": "wrong"})
        with self.assertRaises(ValueError):
            module.make_payload(self.record, self.folder, 1, {})


if __name__ == "__main__":
    unittest.main()
