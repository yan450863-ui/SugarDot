import assert from 'node:assert/strict'
import { test } from 'node:test'
import { resolve } from 'node:path'
import { pathToFileURL } from 'node:url'

const entry = process.env.DSH_SDK_SERVER_ENTRY ?? resolve(
  process.env.DSH_STAGE_NM ?? 'toolchains/out/engine-build/stage/node_modules',
  '@deepseek-ai/dsh-sdk-jsonrpc-server/lib/index.js',
)
const { HarnessSdkJsonRpcServer } = await import(pathToFileURL(entry))
const dispatch = HarnessSdkJsonRpcServer.prototype.handleRequest
const expectedMethod = 'android/session/cancel'

function fixture() {
  function agent(id) {
    const log = []
    let idle
    const completion = new Promise(resolve => { idle = resolve })
    return {
      session: { id }, id, status: 'running', log,
      inbox: { hasPending: true, clear: () => log.push('clear') },
      cancel: reason => log.push(reason),
      whenIdle() { return this.status === 'idle' ? Promise.resolve() : completion },
      settle() { this.status = 'idle'; idle() },
    }
  }
  const a = agent('a')
  const b = agent('b')
  const sessions = new Map([[a.id, { handle: { agent: a } }], [b.id, { handle: { agent: b } }]])
  const notes = []
  const server = Object.create(HarnessSdkJsonRpcServer.prototype)
  Object.assign(server, { initialized: true, sessions, transport: { notify: (method, params) => notes.push({ method, ...params }) }, ctx: { agents: new Map([[a.id, a], [b.id, b]]) } })
  return { server, a, b, notes }
}

test('stop targets only its SDK-owned conversation and waits for actual idle', async () => {
  const { server, a, b, notes } = fixture()
  let done = false
  const stopping = dispatch.call(server, expectedMethod, { sessionId: 'a' }).then(r => { done = true; return r })
  await Promise.resolve()
  assert.equal(done, false)
  assert.deepEqual(a.log, ['clear', { kind: 'user' }])
  assert.deepEqual(notes, [{ method: 'android.session.cancelling', sessionId: 'a' }])
  assert.equal(b.status, 'running')
  assert.deepEqual(b.log, [])
  a.settle()
  assert.deepEqual(await stopping, { stopped: true })
  assert.deepEqual(notes[1], { method: 'android.session.cancelled', sessionId: 'a' })
  assert.equal(server.sessions.size, 2)
  assert.equal(b.status, 'running')
})

test('stop before opening a conversation is a no-op and opens nothing', async () => {
  const { server, a, b, notes } = fixture()
  assert.deepEqual(await dispatch.call(server, expectedMethod, { sessionId: 'not-yet-opened' }), { stopped: true })
  assert.equal(server.sessions.size, 2)
  assert.deepEqual(a.log, [])
  assert.deepEqual(b.log, [])
})

test('idle cancellation clears pending input without cancelling a finished turn', async () => {
  const { server, a } = fixture()
  a.settle()
  assert.deepEqual(await dispatch.call(server, expectedMethod, { sessionId: 'a' }), { stopped: true })
  assert.deepEqual(a.log, ['clear'])
})

test('rejects malformed IDs and stale SDK ownership', async () => {
  const { server, a } = fixture()
  await assert.rejects(dispatch.call(server, expectedMethod, {}), /non-empty sessionId/)
  await assert.rejects(dispatch.call(server, expectedMethod, { sessionId: '' }), /non-empty sessionId/)
  server.ctx.agents.delete(a.id)
  await assert.rejects(dispatch.call(server, expectedMethod, { sessionId: 'a' }), /disposed/)
  assert.deepEqual(a.log, [])
})
