// Run against the assembled engine, including the Android profile and its package manifest.
// DSH_STAGE_NM=<engine>/node_modules node --test js/test/workspace-engine.test.mjs
import test from 'node:test'
import assert from 'node:assert/strict'
import { mkdirSync, mkdtempSync, realpathSync, rmSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { dirname, join, resolve } from 'node:path'
import { startEngine } from './fixtures/engine-harness.mjs'

const stage = process.env.DSH_STAGE_NM

test('the built Android profile resolves both workspace SDK methods', {
  skip: stage ? false : 'Set DSH_STAGE_NM to the built engine node_modules directory',
  timeout: 45_000,
}, async () => {
  const root = mkdtempSync(join(tmpdir(), 'dsh-workspace-engine-'))
  const project = join(root, 'project')
  const sessionId = 'workspace-profile-smoke'
  const engineDir = dirname(resolve(stage))
  let engine
  try {
    mkdirSync(project)
    const rootPath = realpathSync(project)
    engine = startEngine({ engineDir, home: root })
    const binding = await engine.call('android/workspace/bind', { sessionId, rootPath }, 15_000)
    assert.equal(binding.rootPath, rootPath)

    const details = await engine.call('android/workspace/details', { sessionId }, 15_000)
    assert.equal(details.rootPath, rootPath)
    assert.deepEqual(details.instructionSources, [])
    assert.deepEqual(details.history, [])
  } finally {
    try { await engine?.stop() }
    finally { rmSync(root, { recursive: true, force: true }) }
  }
})
