import test from 'node:test'
import assert from 'node:assert/strict'
import net from 'node:net'
import { once } from 'node:events'
import { BridgePeer } from '../packages/plugin-device/bridge.js'

test('Linux abstract bridge carries requests and notifications before and after connection', {
  skip: process.platform !== 'linux',
  timeout: 5000,
}, async context => {
  const name = `dsh-bridge-test-${process.pid}-${Date.now()}`
  const server = net.createServer()
  context.after(() => server.close())
  server.listen({ path: '\0' + name })
  await once(server, 'listening')
  const accepted = once(server, 'connection')
  const peer = BridgePeer.fromAbstractSocket(name)
  context.after(() => peer.close())
  const result = peer.request('capability/list', {}, { timeoutMs: 2000 })
  const [socket] = await accepted
  context.after(() => socket.destroy())
  socket.setEncoding('utf8')
  const [requestText] = await once(socket, 'data')
  const request = JSON.parse(requestText.trim())
  assert.equal(request.method, 'capability/list')
  socket.write(JSON.stringify({ jsonrpc: '2.0', id: request.id, result: [{ name: 'file_read' }] }) + '\n')
  assert.deepEqual(await result, [{ name: 'file_read' }])

  const notified = once(peer, 'notification')
  socket.write(JSON.stringify({ jsonrpc: '2.0', method: 'capability/changed', params: {} }) + '\n')
  assert.deepEqual(await notified, ['capability/changed', {}])
  const pending = peer.request('capability/invoke', { tool: 'file_read' }, { timeoutMs: 2000 })
  socket.end()
  await assert.rejects(pending, { code: 'BRIDGE_CLOSED' })
})

test('Linux abstract bridge reports a missing endpoint without an unhandled socket error', {
  skip: process.platform !== 'linux',
  timeout: 5000,
}, async context => {
  const peer = BridgePeer.fromAbstractSocket(`dsh-missing-${process.pid}-${Date.now()}`)
  context.after(() => peer.close())
  await assert.rejects(peer.request('capability/list', {}, { timeoutMs: 2000 }))
  assert.equal(peer.closed, true)
})
