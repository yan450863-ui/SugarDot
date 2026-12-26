import test from 'node:test'
import assert from 'node:assert/strict'
import { existsSync, mkdirSync, mkdtempSync, rmSync, writeFileSync } from 'node:fs'
import { join } from 'node:path'
import { tmpdir } from 'node:os'
import { pruneSources } from '../scripts/prune-dsh-sources.mjs'

test('strip only compiled libraries, preserving assets and source entry points', t => {
  const root = mkdtempSync(join(tmpdir(), 'android-stage-'))
  t.after(() => rmSync(root, { recursive: true, force: true }))
  function make(name, extra = {}, code = '') {
    const pkg = join(root, 'node_modules/@deepseek-ai', name)
    mkdirSync(join(pkg, 'src/ui'), { recursive: true })
    mkdirSync(join(pkg, 'lib'))
    writeFileSync(join(pkg, 'package.json'), JSON.stringify({ main: './lib/index.js', exports: { './src/*': './src/*' }, ...extra }))
    writeFileSync(join(pkg, 'lib/index.js'), code)
    writeFileSync(join(pkg, 'src/code.ts'), 'code')
    writeFileSync(join(pkg, 'src/ui/view.tsx'), 'view')
    writeFileSync(join(pkg, 'src/LICENSE'), 'notice')
    return pkg
  }
  const compiled = make('compiled', {}, 'require.resolve("@deepseek-ai/worker/src/code.ts")')
  const keep = [make('worker'), make('native', { main: './src/code.ts' }), make('cli', { bin: './src/code.ts' }),
    make('local', {}, 'import "../src/code.ts"'), make('missing', { main: './lib/missing.js' })]
  assert.deepEqual(pruneSources(root), { files: 2, bytes: 8 })
  assert.ok(keep.every(pkg => existsSync(join(pkg, 'src/code.ts'))))
  assert.ok(existsSync(join(compiled, 'src/LICENSE')) && existsSync(join(compiled, 'lib/index.js')))
  assert.equal(pruneSources(root).files, 0)
})
