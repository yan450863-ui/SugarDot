#!/usr/bin/env python3
"""Run the phone prompt entry point from the APK, isolated from the checkout."""
import argparse
import io
import json
import subprocess
import tempfile
import zipfile
from pathlib import Path

PREFIX = 'node_modules/@dsh-android/prompts/'
SOURCE = Path(__file__).resolve().parents[1] / 'js/packages/prompts'
SMOKE = """
import assert from 'node:assert/strict';
import { systemPromptSection, capabilityGuides } from './phone.js';
assert.ok(systemPromptSection('zh').trim());
assert.match(capabilityGuides([{name:'github_release'}]).github, /github_release/);
"""


def verify(apk, node):
    with zipfile.ZipFile(apk) as package:
        engine = package.read('assets/engine.zip')
    with tempfile.TemporaryDirectory(prefix='sugardot-prompts-') as folder:
        with zipfile.ZipFile(io.BytesIO(engine)) as archive:
            # Never fill in missing modules from the checkout or execute foreign code.
            names = set(archive.namelist())
            for file in SOURCE.rglob('*'):
                if not file.is_file() or file.suffix not in {'.js', '.json', '.mjs'}:
                    continue
                relative = file.relative_to(SOURCE)
                entry = PREFIX + relative.as_posix()
                if entry not in names:
                    continue  # A missing transitive import must fail in Node itself.
                data = archive.read(entry)
                if relative.as_posix() == 'package.json':
                    if json.loads(data).get('type') != 'module':
                        raise ValueError('Expected ESM prompts package')
                elif data.replace(b'\r\n', b'\n') != file.read_bytes().replace(b'\r\n', b'\n'):
                    raise ValueError(f'Packaged prompt differs from source: {entry}')
                dest = Path(folder) / relative
                dest.parent.mkdir(parents=True, exist_ok=True)
                dest.write_bytes(data)
        if PREFIX + 'package.json' not in names:
            raise ValueError('Missing prompts/package.json')
        subprocess.run([node, '--input-type=module', '-e', SMOKE], cwd=folder,
                       check=True, timeout=20)
    print('APK phone.js loaded, system prompt and GitHub guide generated')


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--apk', required=True, type=Path)
    parser.add_argument('--node', default='node')
    args = parser.parse_args()
    verify(args.apk, args.node)
