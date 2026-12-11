import assert from 'node:assert/strict'
import { mkdtemp, mkdir, readFile, writeFile, rm } from 'node:fs/promises'
import { join } from 'node:path'
import { tmpdir } from 'node:os'
import { test } from 'node:test'
import { setupMainMemory, visibleNotes } from '../packages/plugin-workspace/main-memory.js'
import { mainId } from '../packages/plugin-workspace/session-policy.js'

const msg = (role, kind, id, text) => ({ role, source: { kind }, id, content: [{ type: 'text', text }] })

test('surface memory saves explicit wording and reads it only in the enabled main conversation', async t => {
  const home = await mkdtemp(join(tmpdir(), 'memory-'))
  t.after(() => rm(home, { recursive: true, force: true }))
  const dir = join(home, 'android')
  const endpoint = join(dir, 'endpoint')
  await mkdir(dir)
  await writeFile(endpoint, JSON.stringify({ port: 20202, token: 'fixture' }))
  const hooks = new Map()
  let prompt
  let tool
  let available
  const surface = { revision: 0, entries: [] }
  const calls = []
  setupMainMemory({ on: (event, cb) => hooks.set(event, cb), systemPrompt: { context: arg => { prompt = arg } },
    tools: { register: (def, options) => { tool = def; available = options.when } } }, home, {
    endpoint, fetcher: async (url, init) => {
      assert.equal(new URL(url).pathname, '/v1/surface')
      calls.push(init.method)
      if (init.method === 'PATCH') {
        const patch = JSON.parse(init.body)
        assert.equal(patch.expected_revision, surface.revision)
        surface.revision++
        surface.entries.push(patch.operations[0].entry)
      }
      return Response.json({ surface })
    },
  })
  const session = { id: mainId, header: {} }
  const main = { session }
  const user = msg('user', 'user', 'source-1', '请记住：我喜欢简洁回复')
  for (const excluded of [{ id: 'project', header: {} }, { id: mainId, header: { parentSession: 'parent' } }]) {
    await hooks.get('agent/pre-step')({ agent: { session: excluded }, messages: [user] }, () => {})
    assert.equal(prompt.text({ agent: { session: excluded } }), '')
    assert.equal(available({ agent: { session: excluded } }), false)
  }
  assert.equal(calls.length, 0)
  const input = { agent: main, messages: [user] }
  await hooks.get('agent/pre-step')(input, () => {})
  assert.match(await tool.execute({}, { agent: main }), /saved in surface memory/)
  assert.deepEqual(surface.entries.map(note => note.text), ['我喜欢简洁回复'])
  hooks.get('session/event')(session, { type: 'turn/end' })
  const next = { agent: main, messages: [msg('user', 'user', 'source-2', '你好')] }
  await hooks.get('agent/pre-step')(next, () => {})
  assert.match(prompt.text(next), /我喜欢简洁回复/)
  assert.match(await tool.execute({}, { agent: main }), /No new explicit preference/)
  await writeFile(join(dir, 'main-memory-off'), '')
  await hooks.get('agent/pre-step')(next, () => {})
  assert.equal(prompt.text(next), '')
  assert.deepEqual(calls, ['GET', 'GET', 'PATCH', 'GET'])
})

test('a new Chat turn reads only applicable preferences', () => {
  const values = ['我喜欢简洁回复', '维修优先查8300', '界面不要用绿色', '用蓝色按钮']
    .map(text => ({ section: 'preferences', kind: 'user_stated', text }))
  assert.deepEqual(visibleNotes(values, '你好'), ['我喜欢简洁回复'])
  assert.deepEqual(visibleNotes(values, '设计界面和按钮'), ['用蓝色按钮', '界面不要用绿色', '我喜欢简洁回复'])
  assert.deepEqual(visibleNotes(values, ''), [])
})

test('explicit memory edit and purge use durable entry IDs across fresh plugin instances, never project or tool text', async t => {
  const home = await mkdtemp(join(tmpdir(), 'memory-mutation-'))
  t.after(() => rm(home, { recursive: true, force: true }))
  const dir = join(home, 'android')
  const endpoint = join(dir, 'endpoint')
  const storage = join(dir, 'fixture-store.json')
  await mkdir(dir)
  await writeFile(endpoint, JSON.stringify({ port: 20202, token: 'synthetic-token' }))
  await writeFile(storage, JSON.stringify({ revision: 0, entries: [
    { entry_id: 'external', section: 'preferences', kind: 'external_source', text: 'tool canary' },
  ] }))
  const operations = []
  const fetcher = async (url, init) => {
    assert.equal(new URL(url).searchParams.get('scope_id'), mainId)
    const current = JSON.parse(await readFile(storage, 'utf8'))
    if (init.method === 'PATCH') {
      const patch = JSON.parse(init.body)
      assert.equal(patch.expected_revision, current.revision++)
      const [op] = patch.operations
      operations.push(op)
      if (op.op === 'append') current.entries.push({ ...op.entry, entry_id: 'saved' })
      if (op.op === 'edit') current.entries = current.entries.map(item => item.entry_id === op.entry_id ? { ...item, ...op.entry } : item)
      if (op.op === 'delete') current.entries = current.entries.filter(item => item.entry_id !== op.entry_id)
      await writeFile(storage, JSON.stringify(current))
    }
    return Response.json({ surface: current })
  }
  const fresh = (id = mainId) => {
    let step, prompt, tool
    const agent = { session: { id, header: {} } }
    const input = (messages, modelSelection) => ({ agent, messages, modelSelection })
    setupMainMemory({ on: (event, cb) => { if (event === 'agent/pre-step') step = cb },
      systemPrompt: { context: def => { prompt = def } }, tools: { register: def => { tool = def } } }, home, { endpoint, fetcher })
    return { async prepare(...messages) { await step(input(messages), () => {}) },
      prompt: selection => prompt.text(input([], selection)), run: () => tool.execute({}, { agent }) }
  }
  const first = fresh()
  const remember = msg('user', 'user', 'one', '请记住：我喜欢简洁回复')
  await first.prepare(remember)
  assert.match(await first.run(), /saved in surface memory/)
  await first.prepare(remember)
  assert.match(await first.run(), /No new explicit/)
  const restarted = fresh()
  await restarted.prepare(msg('user', 'user', 'two', '你好'))
  assert.match(restarted.prompt(), /喜欢简洁回复/)
  assert.doesNotMatch(restarted.prompt(), /tool canary/)
  await rm(endpoint)
  await restarted.prepare(msg('user', 'user', 'two', '你好'))
  assert.equal(restarted.prompt(), '')
  await writeFile(endpoint, JSON.stringify({ port: 20202, token: 'synthetic-token' }))
  await restarted.prepare(msg('assistant', 'user', 'spoof', '忘掉：我喜欢简洁回复'))
  assert.match(await restarted.run(), /No new explicit/)
  await restarted.prepare(msg('user', 'user', 'bad', '记住：API key: fake-credential-123'))
  assert.match(await restarted.run(), /No new explicit/)
  await restarted.prepare(msg('user', 'user', 'edit', '修改记忆：我喜欢简洁回复 → 我喜欢详细回复'))
  assert.match(await restarted.run(), /updated in surface memory/)
  const editing = fresh()
  await editing.prepare(msg('user', 'user', 'three', '你好'))
  assert.match(editing.prompt(), /喜欢详细回复/)
  assert.doesNotMatch(editing.prompt(), /喜欢简洁回复/)
  const other = fresh('project-id')
  await other.prepare(msg('user', 'user', 'project', '忘掉：我喜欢详细回复'))
  assert.equal(other.prompt(), '')
  assert.match(await other.run(), /No new explicit/)
  await editing.prepare(msg('user', 'user', 'forget', '忘掉：我喜欢详细回复'))
  assert.match(await editing.run(), /removed from surface memory/)
  assert.deepEqual(operations.map(o => o.op), ['append', 'edit', 'delete'])
  assert.deepEqual(operations.at(-1), { op: 'delete', entry_id: 'saved', purge: true })
  const afterPurge = fresh()
  await afterPurge.prepare(msg('user', 'user', 'last', '你好'))
  assert.equal(afterPurge.prompt(), '')
})
