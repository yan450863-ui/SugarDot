import assert from 'node:assert/strict'
import { mkdtemp, mkdir, readFile, writeFile, rm } from 'node:fs/promises'
import { join } from 'node:path'
import { tmpdir } from 'node:os'
import { test } from 'node:test'
import { betaPayload, betaFetch } from '../packages/bundle-android/beta-transport.mjs'
import { setupMainMemory } from '../packages/plugin-workspace/main-memory.js'
import { mainId } from '../packages/plugin-workspace/session-policy.js'

const msg = (role, kind, id, text) => ({ role, source: { kind }, id, content: [{ type: 'text', text }] })

test('beta forwards typed text, keeps the retry identity and retires on the server receipt', async t => {
  const home = await mkdtemp(join(tmpdir(), 'beta-'))
  t.after(() => rm(home, { recursive: true, force: true }))
  const user = msg('user', 'user', 'turn-2', 'second')
  const messages = [msg('user', 'user', 'turn-1', 'first'), msg('assistant', 'model', 'answer', 'reply'),
    msg('user', 'runtime-context', 'inject', 'private'), user]
  const payload = betaPayload({ sessionId: 'session', messages })
  assert.deepEqual(payload.history, [{ role: 'user', content: 'first' }, { role: 'assistant', content: 'reply' }])
  assert.equal(payload.text, 'second')
  assert.equal(betaPayload({ sessionId: 'session', messages: [user] }).message_id, payload.message_id)
  const env = { DSH_BETA_URL: 'https://relay.test', DSH_BETA_INSTALL: 'fixture', DSH_BETA_RETIRED: join(home, 'retired'),
    DSH_BETA_WARNING: join(home, 'warning.json') }
  const init = { body: JSON.stringify(payload) }
  let calls = 0
  const fetcher = async (url, init) => {
    calls++
    assert.equal(url, 'https://relay.test/api/beta/v1/chat')
    assert.equal(init.headers.get('authorization'), 'Bearer fixture')
    return Response.json({ error: { code: calls === 1 ? 'beta_blocked' : 'beta_revoked' } }, { status: 403 })
  }
  assert.equal((await betaFetch(init, fetcher, env)).status, 403)
  assert.deepEqual(JSON.parse(await readFile(env.DSH_BETA_WARNING, 'utf8')), { id: payload.message_id, code: 'beta_blocked' })
  assert.equal((await betaFetch(init, fetcher, env)).status, 403)
  assert.deepEqual(JSON.parse(await readFile(env.DSH_BETA_WARNING, 'utf8')), { id: payload.message_id, code: 'beta_revoked' })
  assert.equal((await betaFetch(init, fetcher, env)).status, 403)
  assert.equal(calls, 2)
})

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
  assert.equal(available({ agent: main, modelSelection: { provider: 'sugardot-beta' } }), false)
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
  assert.equal(prompt.text({ ...next, modelSelection: { provider: 'sugardot-beta' } }), '')
  await writeFile(join(dir, 'main-memory-off'), '')
  await hooks.get('agent/pre-step')(next, () => {})
  assert.equal(prompt.text(next), '')
  assert.deepEqual(calls, ['GET', 'GET', 'PATCH', 'GET'])
})
