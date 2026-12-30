import test from 'node:test'
import assert from 'node:assert/strict'
import { once } from 'node:events'
import { createInterface } from 'node:readline'
import { createRequire } from 'node:module'
import { pairingManager } from '../packages/dsh-next-remote-bridge/pairing.js'
import { connectClient, createAccessRecord } from '../packages/dsh-next-remote-bridge/transport.js'
const ssh2 = createRequire(new URL('../packages/dsh-next-remote-bridge/package.json', import.meta.url))('ssh2')

for (const fixedRoot of [true, false]) test((fixedRoot ? 'Codex' : 'DSH') + ' paired PowerShell is opt-in per device and stops on revoke',
  { skip: process.platform !== 'win32', timeout: 15000 }, async t => {
    const record = createAccessRecord().payload
    const host = '127.0.0.1', root = process.cwd(), user = fixedRoot ? 'sugardot-codex' : 'sugardot'
    const clients = new Map()
    const manager = pairingManager({ record, host, root, user, fixedRoot, save: async devices => { record.devices = devices },
      disconnect: username => manager.stopTerminal(username) })
    const server = new ssh2.Server({ hostKeys: [record.privateKey] }, client => {
      clients.set(client, undefined)
      connectClient(client, null, manager, clients, null, true)
      client.once('close', () => clients.delete(client))
    })
    const phone = new ssh2.Client()
    t.after(async () => {
      phone.destroy()
      for (const client of clients.keys()) client.end()
      server.close()
      await manager.close()
    })
    server.listen(0, host)
    await once(server, 'listening')
    async function pair() {
      const code = JSON.parse(manager.refresh().slice('SugarDot/1 '.length))
      let device
      await manager.issue(manager.authenticate(user, code.token).ticket, { writableEnded: true, end(line) { device = JSON.parse(line) } })
      return device
    }
    const device = await pair(), other = await pair()
    const toggle = enable => manager.handle('terminal:' + JSON.stringify({ username: device.username, directory: root, enable }))
    phone.connect({ host, port: server.address().port, username: device.username, password: device.password,
      hostVerifier: key => key.equals(ssh2.utils.parseKey(record.privateKey).getPublicSSH()) })
    await once(phone, 'ready')
    const code = JSON.parse(manager.refresh().slice('SugarDot/1 '.length))
    const { createHash } = await import('node:crypto')
    const receipt = createHash('sha256').update(code.token).digest('hex')
    const resume = await new Promise((resolve,reject)=>phone.exec('sugardot-resume-v1 '+receipt,
      {env:{SUGARDOT_PHONE:'Redmi K70'}},(e,channel)=>e?reject(e):resolve(channel)))
    let reply = ''
    for await (const chunk of resume) reply += chunk
    assert.equal(reply,'OK\n')
    assert.equal(record.devices.length,2)
    assert.equal(record.devices[0].name,'Redmi K70')
    const open = () => new Promise((resolve, reject) => phone.exec('sugardot-powershell-v1', (e, channel) => e ? reject(e) : resolve(channel)))
    await assert.rejects(open())
    await toggle(true)
    assert.equal(manager.canTerminal(other.username), false)
    const stream = await open()
    const lines = createInterface({ input: stream })[Symbol.asyncIterator]()
    stream.write('$n=40\r\nWrite-Output ($n+2)\r\n')
    assert.equal((await lines.next()).value, '42')
    const closed = once(stream, 'close')
    await toggle(false)
    await closed
    assert.equal(manager.paired(device.username), true)
    assert.equal(manager.online, 0)
    await assert.rejects(open())
    await toggle(true)
    const again = await open()
    again.resume()
    const removed = once(again, 'close')
    await manager.handle('remove:' + device.username)
    await removed
    assert.equal(manager.canTerminal(device.username), false)
  })
