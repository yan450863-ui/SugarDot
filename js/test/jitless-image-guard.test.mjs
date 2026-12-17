import assert from 'node:assert/strict'
import { readFile } from 'node:fs/promises'
import { spawnSync } from 'node:child_process'
import { resolve } from 'node:path'
import test from 'node:test'

const patchPath = new URL('../patches/39-android-jitless-image-guard.patch', import.meta.url)

test('Android probes WebAssembly before loading sharp and maps runtime failures', async () => {
  const patch = await readFile(patchPath, 'utf8')
  assert.match(patch, /new WebAssembly\.Module\(Uint8Array\.from\(/)
  assert.match(patch, /new WebAssembly\.Instance\(module\)/)
  assert.match(patch, /instance\.exports\.probe\(\)/)
  assert.match(patch, /IMAGE_RUNTIME_UNAVAILABLE/)
  assert.match(patch, /图片处理运行时不可用/)
  assert.equal((patch.match(/^\+\s*const sharp = requireSharpForAndroid\(\);$/gm) ?? []).length, 3)
})

const stage = process.env.DSH_TEST_ENGINE_STAGE
for (const compat of [false, true]) {
  test(`Android sharp and HTTP work with compatibility mode ${compat ? 'on' : 'off'}`, { skip: !stage }, async () => {
    const source = await readFile(new URL('../../app/src/main/java/io/github/jackwener/dsh/core/engine/EngineRuntimeEnv.kt', import.meta.url), 'utf8')
    const flags = JSON.parse(`[${source.match(/val COMPAT_OPTIONS = listOf\(([^)]+)\)/)[1]}]`)
    const run = spawnSync(process.execPath, [...(compat ? flags : []), '-e', `
      const assert = require('node:assert/strict')
      const server = require('node:http').createServer((_, res) => res.end('ok'))
      Object.defineProperty(process, 'platform', { value: 'android' })
      Object.defineProperty(process, 'arch', { value: 'arm64' })
      server.listen(0, '127.0.0.1', async () => {
        try {
          const response = await fetch('http://127.0.0.1:' + server.address().port)
          assert.equal(await response.text(), 'ok')
          const sharp = require('sharp')
          const png = await sharp({ create: { width: 32, height: 32, channels: 3, background: 'red' } }).png().toBuffer()
          const { info } = await sharp(png).resize(8, 8).jpeg().toBuffer({ resolveWithObject: true })
          assert.equal(info.format, 'jpeg')
          assert.equal(info.width, 8)
        } finally { server.close() }
      })
    `], { cwd: resolve(stage), encoding: 'utf8', timeout: 60000 })
    assert.equal(run.status, 0, run.error?.message || run.stderr)
  })
}
