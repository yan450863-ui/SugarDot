// Run from this package with DSH_SDK_STAGE pointing at an engine stage.
// The listener is forced to loopback. All pairing data is ephemeral and local.
import assert from 'node:assert/strict'
import { createHash } from 'node:crypto'
import { once } from 'node:events'
import { registerHooks, syncBuiltinESMExports } from 'node:module'
import os from 'node:os'
import path from 'node:path'
import { createInterface } from 'node:readline'
import { pathToFileURL } from 'node:url'
import test from 'node:test'
import ssh2 from 'ssh2'

test('paired phone reopens, replaces a half-open channel, and can reconnect after host restart', {
  timeout: 18000, skip: !process.env.DSH_SDK_STAGE,
}, async t => {
  const anchor = pathToFileURL(path.resolve(process.env.DSH_SDK_STAGE, 'index.js')).href
  const hooks = registerHooks({
    resolve(id, context, next) {
      return next(id, id.startsWith('@deepseek-ai/') ? { ...context, parentURL: anchor } : context)
    },
  })
  const listen = ssh2.Server.prototype.listen
  let port, stop, record, starts = 0, released = 0
  const clients = new Set()
  t.after(async () => {
    for (const client of clients) client.destroy()
    await stop?.()
    hooks.deregister()
    t.mock.restoreAll()
    syncBuiltinESMExports()
  })
  t.mock.method(os, 'networkInterfaces', () => ({ wifi: [{ family: 'IPv4', address: '192.168.77.9' }] }))
  syncBuiltinESMExports()
  t.mock.method(ssh2.Server.prototype, 'listen', function (_port, host, ready) {
    assert.equal(host, '192.168.77.9')
    return listen.call(this, 0, '127.0.0.1', () => { port = this.address().port; ready() })
  })
  const { apply } = await import('../index.js')
  const ctx = {
    credentials: { readRecord: async () => record, modifyRecord: async (_, fn) => record = await fn(record) },
    effect: async fn => { stop = await fn() },
    inject: () => { starts++; return { dispose: async () => { released++ } } },
    on: () => () => {},
    get: key => ({
      llm: {
        listProviders: () => [{ id: 'test' }], listModels: async () => [{ id: 'example' }],
        resolveCallConfig: async () => ({}),
      },
      agentDefaultModel: { currentSelection: () => ({ provider: 'test', model: 'example' }) },
    })[key],
  }
  const boot = () => apply(ctx, { listenAddress: '', port: 2223, username: 'fixture', allowedRoot: process.cwd() })
  await boot()
  const { pairingManager } = await import('../pairing.js')
  const paired = pairingManager({ record: record.payload, host: '192.168.77.9', port: 2222,
    user: 'fixture', root: process.cwd(), save: async devices => { record.payload.devices = devices } })
  const invitation = JSON.parse(paired.refresh().slice('SugarDot/1 '.length))
  assert.equal(invitation.port, 2222)
  const identity = paired.authenticate('fixture', invitation.token)
  let device
  await paired.issue(identity.ticket, { end: line => { device = JSON.parse(line) }, writableEnded: true })
  assert.ok(!paired.authenticate('fixture', invitation.token))
  await stop()
  await boot()
  async function open(instance) {
    const client = new ssh2.Client()
    clients.add(client)
    client.on('close', () => clients.delete(client))
    const ready = once(client, 'ready')
    client.connect({ ...device, host: '127.0.0.1', port, readyTimeout: 2500,
      hostVerifier: key => 'SHA256:' + createHash('sha256').update(key).digest('base64').replace(/=+$/, '') === invitation.fingerprint,
    })
    await ready
    const channel = await new Promise((resolve, reject) => client.exec("sh -c 'while IFS= read -r l; do :; done; dsh --profile sdk'",
      (err, stream) => err ? reject(err) : resolve(stream)))
    const lines = createInterface({ input: channel })[Symbol.asyncIterator]()
    channel.write('DSH_REMOTE_ID=' + instance + '\nDSH_REMOTE_WORKDIR=\n\n')
    assert.match((await lines.next()).value, /^DSH-REMOTE-OK /)
    let id = 0
    async function request(method, params = {}) {
      channel.write(JSON.stringify({ jsonrpc: '2.0', id: ++id, method, params }) + '\n')
      const reply = JSON.parse((await lines.next()).value)
      assert.equal(reply.id, id)
      assert.equal(reply.error, undefined, reply.error?.message)
      return reply.result
    }
    assert.equal((await request('initialize', { cwd: process.cwd() })).sugarDotPhoneModels, 1)
    return { client, request, channel }
  }
  const first = await open('phone')
  const stillConnected = await open('phone-test')
  const closed = once(first.channel, 'close')
  const second = await open('phone')
  await closed
  assert.equal((await second.request('phone/models')).models[0].model, 'example')
  assert.equal((await stillConnected.request('desktop/capabilities')).dshScope, 'root')
  assert.equal(released, 1)
  second.client.destroy()
  const third = await open('phone')
  assert.equal((await third.request('phone/models')).models.length, 1)
  await third.request('shutdown')
  await stop()
  await boot()
  const afterRestart = await open('phone')
  assert.equal((await afterRestart.request('phone/models')).models.length, 1)
  await stop()
  stop = null
  assert.equal(released, starts)
})
