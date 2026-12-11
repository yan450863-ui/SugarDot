import hashlib
import importlib.util
import io
import json
import tempfile
import unittest
import warnings
import zipfile
from pathlib import Path

spec = importlib.util.spec_from_file_location(
    "verify_canvas_bundle", Path(__file__).with_name("verify-canvas-bundle.py")
)
verify = importlib.util.module_from_spec(spec)
spec.loader.exec_module(verify)


class CanvasBundleTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        self.apk = self.root / "app.apk"
        self.engine = self.root / "engine.zip"
        self.record = self.root / "app.build.json"
        self.source = b"export const value = 'canvas';\n"
        for rel in verify.CANVAS_MODULES:
            file = self.root / "js" / "packages" / rel
            file.parent.mkdir(parents=True, exist_ok=True)
            file.write_bytes(self.source)

    def build(self, overrides=None, marker=None, duplicate=False):
        overrides = overrides or {}
        package = io.BytesIO()
        with zipfile.ZipFile(package, "w") as nested:
            for rel in verify.CANVAS_MODULES:
                path = "node_modules/@dsh-android/" + rel
                content = overrides.get(rel, self.source.replace(b"\n", b"\r\n"))
                if content is not None:
                    nested.writestr(path, content)
                if duplicate and rel == "plugin-workspace/canvas.js":
                    with warnings.catch_warnings():
                        warnings.simplefilter("ignore", UserWarning)
                        nested.writestr(path, self.source)
        data = package.getvalue()
        self.engine.write_bytes(data)
        engine_sha = hashlib.sha256(data).hexdigest()
        with zipfile.ZipFile(self.apk, "w") as apk:
            apk.writestr("assets/engine.zip", data)
            apk.writestr("assets/engine.sha256", (marker or engine_sha) + "  engine.zip\n")
        self.record.write_text(json.dumps({
            "versionName": "3.1.8",
            "versionCode": 109,
            "apk": {"sha256": verify.digest(self.apk).upper()},
            "engineSha256": engine_sha.upper(),
        }), encoding="utf-8-sig")
        return engine_sha

    def test_windows_checkout_and_matched_build_record(self):
        engine_sha = self.build()
        status = verify.check(self.apk, self.root, self.engine, self.record)
        self.assertEqual(status["engineSha256"], engine_sha)
        self.assertEqual(status["buildRecordVersionCode"], 109)
        self.assertEqual(status["canvasBundle"]["canvasSha256"], verify.normalized_sha(self.source))

    def test_fails_even_if_stale_bundle_has_consistent_digests(self):
        self.build({"plugin-workspace/canvas.js": b"export const value = 'stale';"})
        with self.assertRaisesRegex(ValueError, "canvas.js differs from this checkout"):
            verify.check(self.apk, self.root, self.engine, self.record)

    def test_rejects_missing_or_duplicate_module(self):
        self.build({"plugin-workspace/canvas.js": None})
        with self.assertRaisesRegex(ValueError, "expected exactly one file.*canvas.js"):
            verify.check(self.apk, self.root)
        self.build(duplicate=True)
        with self.assertRaisesRegex(ValueError, "expected exactly one file.*canvas.js"):
            verify.check(self.apk, self.root)

    def test_checks_engine_marker_before_trusting_zip_contents(self):
        self.build(marker="0" * 64)
        with self.assertRaisesRegex(ValueError, "checksum marker"):
            verify.check(self.apk, self.root)

    def test_rejects_mismatched_stage_or_sidecar(self):
        self.build()
        self.engine.write_bytes(b"not this one")
        with self.assertRaisesRegex(ValueError, "differs from the staged engine bundle"):
            verify.check(self.apk, self.root, staged_engine=self.engine)
        record = json.loads(self.record.read_text(encoding="utf-8-sig"))
        record["apk"]["sha256"] = "0" * 64
        self.record.write_text(json.dumps(record), encoding="utf-8")
        with self.assertRaisesRegex(ValueError, "record does not describe this APK"):
            verify.check(self.apk, self.root, build_record=self.record)
