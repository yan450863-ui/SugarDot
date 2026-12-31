import test from 'node:test'
import assert from 'node:assert/strict'
import { mkdtemp, mkdir, writeFile, rm, symlink, realpath, link } from 'node:fs/promises'
import { tmpdir } from 'node:os'
import path from 'node:path'
import { desktopChannel } from '../packages/dsh-next-remote-bridge/desktop.js'
import { desktopMetrics } from '../packages/dsh-next-remote-bridge/metrics.js'

async function example(t) {
  const dir = await realpath(await mkdtemp(path.join(tmpdir(), 'sugardot-preview-')))
  t.after(() => rm(dir, { recursive: true, force: true }))
  const root = path.join(dir, 'shared')
  const folder = path.join(root, 'demo')
  const outside = path.join(dir, 'other')
  await mkdir(folder, { recursive: true })
  await mkdir(outside)
  const id = 'this-session'
  const grants = { files: false, controls: false, chat: true }
  let preset = 'workspace-write', changes = 0
  const header = { cwd: folder, id }
  const agent = { id, status: 'idle', session: { header }, model: { current: () => ({ provider: 'one', model: 'large' }) } }
  const services = {
    workspaceRegistry: { archivedSessionIds: [] },
    sessionController: { list: () => ({ items: [{ sessionId: id, cwd: header.cwd }] }), resolveAgent: () => ({ agent }) },
    sessionQuery: { observeSession: () => ({ header, events: [], [Symbol.dispose]() {} }) },
    llm: { listProviders: () => [{ id: 'one', name: 'Cloud' }], listModels: () => assert.fail('avoid fetching all models'),
      resolveModelInfo: async () => ({ name: 'Fast', contextWindow: 64000, reasoning: { defaultEffort: 'high' } }) },
    permissionPresets: {
      current: () => preset, resolve: value => ({ sandbox: value, approval: value === 'danger-full-access' ? 'never' : 'ask' }),
      catalog: () => ({ options: ['read-only', 'workspace-write', 'danger-full-access', 'other'].map(value => ({ value })) }),
      setPreset: req => { assert.equal(req.sessionId, id); changes++; preset = req.preset },
    },
  }
  const ctx = { get: k => services[k], agents: new Map([[id, agent]]), workingDirectory: { get: () => header.cwd } }
  const channel = desktopChannel(ctx, root, () => grants.chat, new AbortController().signal,
    { files: () => grants.files, controls: () => grants.controls, allSessions: () => true })
  const call = (action, params = {}) => channel(action, { id, workspace: 1, metrics: 1, ...params })
  return { call, dir, root, folder, outside, grants, services, header, agent, changes: () => changes }
}

test('one paired device grant exposes the current route, file preview and allowed session policies', async t => {
  const { call, grants, agent, changes } = await example(t)
  grants.files = true
  grants.controls = true
  const page = await call('read')
  assert.equal(page.selected.name, 'Fast')
  assert.equal(page.selected.providerName, 'Cloud')
  assert.equal(page.selected.defaultEffort, 'high')
  assert.equal(page.permissions.current, 'workspace-write')
  assert.equal(page.permissions.writable, true)
  assert.equal(page.preview, 'available')
  assert.deepEqual((await call('files')).files.map(f => f.name), ['demo'])
  assert.equal((await call('files', { path: 'demo' })).files.length, 0)
  const intent = { preset: 'read-only', expected: 'workspace-write' }
  agent.status = 'running'
  assert.equal((await call('permission', intent)).error, 'busy')
  agent.status = 'idle'
  assert.equal((await call('permission', { ...intent, preset: 'danger-full-access' })).error, 'permission')
  assert.equal((await call('permission', { ...intent, preset: 'other' })).error, 'permission')
  assert.equal(changes(), 0)
  assert.equal((await call('permission', intent)).permissions.current, 'read-only')
  assert.equal((await call('read')).permissions.current, 'read-only')
  assert.equal(changes(), 1)
  const full = { expected: 'read-only', preset: 'danger-full-access', confirmFull: true }
  assert.equal((await call('permission', full)).permissions.current, full.preset)
  assert.equal((await call('read')).permissions.current, full.preset)
  assert.equal((await call('permission', intent)).error, 'permission')
  assert.equal(changes(), 2)
})

test('read only files under the shared root, bound previews and reject traversal, sensitive files and revocation', async t => {
  const { call, folder, outside, grants, header, services } = await example(t)
  await mkdir(path.join(folder, '小图'))
  await writeFile(path.join(folder, '小图', '报告.md'), '# 项目说明')
  await writeFile(path.join(folder, 'long.txt'), '测试'.repeat(36000))
  await writeFile(path.join(folder, '图.png'), Buffer.from([137,80,78,71]))
  await writeFile(path.join(folder, 'big.pdf'), Buffer.alloc(1600000))
  await writeFile(path.join(folder, 'x.exe'), 'not a preview')
  await writeFile(path.join(folder, '.env'), 'private')
  await writeFile(path.join(folder, 'credentials.json'), 'private')
  await writeFile(path.join(outside, 'other.txt'), 'private')
  await symlink(outside, path.join(folder, 'jump'), 'junction')
  await link(path.join(outside, 'other.txt'), path.join(folder, 'linked.txt'))
  grants.files = true
  grants.controls = true
  assert.equal((await call('read')).preview, 'available')
  const shareStatus = await call('status', { id: header.id })
  assert.equal(shareStatus.filesAllowed, true)
  assert.equal(shareStatus.controlsAllowed, true)
  const rows = (await call('files', { path: 'demo' })).files
  assert.equal(rows[0].kind, 'folder')
  assert.deepEqual(rows.map(f => f.name).sort(), ['big.pdf', 'long.txt', '图.png', '小图'].sort())
  assert.equal((await call('preview', { path: 'demo/小图/报告.md' })).document.content, '# 项目说明')
  assert.equal((await call('preview', { path: 'demo/long.txt' })).document.truncated, true)
  assert.equal((await call('preview', { path: 'demo/图.png' })).document.content, 'iVBORw==')
  assert.equal((await call('preview', { path: 'demo/big.pdf' })).error, 'files-size')
  for (const pathname of ['jump/other.txt', 'linked.txt', 'credentials.json', '.env', '../other.txt', 'a:stream.txt', 'x.exe', '/file.txt'])
    assert.deepEqual(await call('preview', { path: pathname.startsWith('/') || pathname.startsWith('..') ? pathname : 'demo/' + pathname }), { error: 'files-unavailable' })
  header.cwd = outside
  // Changing the active project cannot move the user's shared root.
  assert.equal((await call('read')).preview, 'available')
  assert.deepEqual((await call('files')).files.map(f => f.name), ['demo'])
  assert.equal((await call('files', { link: path.join(outside, 'other.txt') })).error, 'files-locked')
  header.cwd = folder
  grants.files = false
  assert.equal((await call('preview', { path: 'demo/图.png' })).error, 'files-locked')
  grants.files = true
  services.workspaceRegistry.archivedSessionIds.push(header.id)
  assert.equal((await call('files')).error, 'hidden')
  grants.chat = false
  assert.equal((await call('files')).error, 'locked')
})

test('calendar uses phone timezone and only settled attempts; cache reads are included once', () => {
  const day = Date.UTC(2026, 11, 26, 16, 5)
  const frame = (type, time, step) => ({ type, time, data: { turn: 1, step,
    usage: { inputTokens: 10, outputTokens: 5, cacheReadTokens: 20, cacheWriteTokens: 3 } } })
  const events = [frame('assistant/attempt', day - 10, 1), frame('assistant/message', day, 1), frame('assistant/message', day + 100, 2)]
  const summary = desktopMetrics(events, {}, [], 'Asia/Shanghai')
  assert.deepEqual(summary.days, [{ day: '2026-12-27', input: 66, output: 10, calls: 2, partial: false }])
  assert.equal(summary.usage.reportedInput, 66)
  assert.equal(summary.usage.read, 40)
  assert.equal(desktopMetrics(events, {}, [], 'UTC').days[0].day, '2026-12-26')
  assert.equal(desktopMetrics(events, {}, [], 'invalid').days, undefined)
})
