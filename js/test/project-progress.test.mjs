import test from 'node:test'
import assert from 'node:assert/strict'
import { mkdtempSync, readFileSync, rmSync, writeFileSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { join, resolve, sep } from 'node:path'
import { readProjectProgress, writeProjectProgress, registerProjectProgress } from '../packages/plugin-workspace/project-progress.js'

const example = { goal: '完成合成项目', completed: ['已读公开说明'], pending: ['核对文件'], files: ['README.md'] }
const inProject = action => {
  const base = resolve(tmpdir())
  const root = mkdtempSync(join(base, 'sugardot-progress-'))
  try { return action(root) }
  finally {
    assert.ok(resolve(root).startsWith(base + sep))
    rmSync(root, { recursive: true, force: true })
  }
}

test('project progress persists across readers and refuses stale writes', () => inProject(root => {
  assert.equal(readProjectProgress(root).revision, null)
  const saved = writeProjectProgress(root, example, null)
  assert.deepEqual(readProjectProgress(root).progress, saved.progress)
  const updated = writeProjectProgress(root, { ...example, pending: [] }, saved.revision)
  assert.throws(() => writeProjectProgress(root, example, saved.revision), /changed/)
  assert.deepEqual(readProjectProgress(root).progress.pending, [])
  assert.equal(JSON.parse(readFileSync(join(root, '.sugardot-progress.json'), 'utf8')).goal, example.goal)
  assert.notEqual(saved.revision, updated.revision)
}))

test('corrupt progress is preserved and limits are enforced', () => inProject(root => {
  writeFileSync(join(root, '.sugardot-progress.json'), '{invalid')
  assert.throws(() => writeProjectProgress(root, example, null))
  assert.equal(readFileSync(join(root, '.sugardot-progress.json'), 'utf8'), '{invalid')
  rmSync(join(root, '.sugardot-progress.json'))
  assert.throws(() => writeProjectProgress(root, { ...example, pending: Array(41).fill('x') }, null), /40/)
}))

test('model tool and injected project context use the same persisted record', async () => {
  const root = mkdtempSync(join(tmpdir(), 'sugardot-progress-tool-'))
  let tool
  const summary = registerProjectProgress({ tools: { register(value) { tool = value } } }, agent => agent?.projectRoot)
  try {
    await tool.execute({ operation: 'save', ...example }, { agent: { projectRoot: root } })
    assert.match(summary({ projectRoot: root }, root, 1000), /完成合成项目/)
    assert.equal(summary({}, root, 1000), '')
    assert.equal(summary({projectRoot:root}, tmpdir(), 1000), '')
    assert.equal(summary({projectRoot:root}, root, 2), '')
    const budget = [...'目标：完成合成项目'].length
    assert.ok([...summary({projectRoot:root}, root, budget)].length <= budget)
    await assert.rejects(tool.execute({ operation: 'read' }, { agent: {} }), /project conversation/)
  } finally {
    assert.ok(resolve(root).startsWith(resolve(tmpdir()) + sep))
    rmSync(root, { recursive: true, force: true })
  }
})
