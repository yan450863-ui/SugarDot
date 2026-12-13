import assert from 'node:assert/strict'
import { readFile } from 'node:fs/promises'
import test from 'node:test'

const patchPath = new URL('../patches/39-android-jitless-image-guard.patch', import.meta.url)

test('Android compatibility mode blocks sharp before WebAssembly can crash the engine', async () => {
  const patch = await readFile(patchPath, 'utf8')
  assert.match(patch, /process\.platform === "android" && typeof WebAssembly === "undefined"/)
  assert.match(patch, /ATTACHMENT_PROJECTION_UNSUPPORTED/)
  assert.match(patch, /turn off compatibility mode or use a text-only model/)
  assert.equal((patch.match(/^\+\s*const sharp = requireSharpForAndroid\(\);$/gm) ?? []).length, 3)
})
